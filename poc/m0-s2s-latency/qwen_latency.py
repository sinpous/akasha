#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""M0 技术验证: 千问实时翻译 (Qwen-LiveTranslate-Realtime) 端到端延迟测量.

链路: Windows 麦克风(16k/16bit/mono PCM) -> WebSocket(JSON, base64 音频)
      -> qwen3.5/3.8-livetranslate-flash-realtime -> 译文文本 + 译音(24k PCM)
      -> 耳机回放 -> 输出 P50/P95 延迟报告.

对应开发计划 11.3 节 M0 与 11.4 节的备选引擎路线(千问, 与豆包 AST 对照).

用法:
    python qwen_latency.py                       # 默认 zh->en, 文本+音频
    python qwen_latency.py --duration 60 --tgt en
    python qwen_latency.py --list-devices
    python qwen_latency.py --probe               # 只测建连与鉴权, 不采集音频

密钥来自环境变量 DASHSCOPE_API_KEY 或同目录 .env (已 gitignore).
协议参见 11.4 与阿里云文档 Qwen-LiveTranslate-Realtime WebSocket 接入.
"""
import argparse
import asyncio
import base64
import json
import os
import pathlib
import sys
import time
from collections import deque

IN_RATE, OUT_RATE = 16000, 24000
CHUNK_SAMPLES = 1600          # 100ms, 与官方示例一致
HERE = pathlib.Path(__file__).resolve().parent

MODELS = {
    "3.8": "qwen3.8-livetranslate-flash-realtime",
    "3.5": "qwen3.5-livetranslate-flash-realtime",
}


def load_env():
    for p in (HERE / ".env", HERE.parent.parent / ".env"):
        if p.exists():
            for line in p.read_text(encoding="utf-8").splitlines():
                line = line.strip()
                if line and not line.startswith("#") and "=" in line:
                    k, v = line.split("=", 1)
                    os.environ.setdefault(k.strip(), v.strip())


def api_url(args):
    if args.url:
        return args.url
    if args.workspace_id:
        return (f"wss://{args.workspace_id}.{args.region}.maas.aliyuncs.com"
                f"/api-ws/v1/realtime?model={args.model}")
    return f"wss://dashscope.aliyuncs.com/api-ws/v1/realtime?model={args.model}"


def session_update(args):
    """3.5 与 3.8 字段不同: 3.8 用 output_modalities/translation, 3.5 用 modalities 等."""
    out = ["text"] if args.modalities == "text" else ["text", "audio"]
    sess = {"translation": {"language": args.tgt}}
    if args.hotwords:
        sess["translation"]["corpus"] = {"phrases": args.hotwords}
    if args.family == "3.8":
        sess["output_modalities"] = out
        if args.voice_clone:
            sess["enable_voice_clone"] = True
            sess["voice_clone_options"] = {"frequency": args.voice_clone}
            sess["voice"] = "default" if args.voice_clone in ("once", "always") else (args.voice or "default")
        elif args.voice:
            sess["voice"] = args.voice
    else:
        sess["modalities"] = out
        sess["sample_rate"] = IN_RATE
        sess["input_audio_format"] = "pcm16"
        sess["output_audio_format"] = "pcm16"
        if args.src:
            sess["input_audio_transcription"] = {"language": args.src,
                                                 "model": "qwen3-asr-flash-realtime"}
        if args.voice_clone:
            sess["enable_voice_clone"] = True
            sess["voice_clone_options"] = {"frequency": args.voice_clone}
            sess["voice"] = "default" if args.voice_clone in ("once", "always") else (args.voice or "default")
        elif args.voice:
            sess["voice"] = args.voice
        if args.turn == "manual":
            sess["turn_detection"] = None
    return {"type": "session.update", "session": sess}


class Runner:
    def __init__(self, args, log):
        self.args, self.log = args, log
        self.t0 = None                  # 首块音频的墙钟
        self.frames = 0
        self.in_q = deque()
        self.out_q = deque(maxlen=400)  # 待播放 PCM bytes
        self.utter = []
        self.cur = None
        self.events = []
        self.error = None
        self.gate_last = None      # 本地 VAD 判定的最近一次语音结束时刻
        self.finished = asyncio.Event()
        self.ready = asyncio.Event()
        self.stop = False

    def wall(self):
        return (time.perf_counter() - self.t0) * 1000 if self.t0 else 0.0

    def new_utt(self):
        if self.cur and self.cur.get("text"):
            self.utter.append(self.cur)
        self.cur = {"src": "", "text": "", "src_first": None, "tgt_first": None,
                    "tgt_done": None, "voice_first": None, "voice_last": None,
                    "tts_bytes": 0, "audio_end_ms": None,
                    "gate_end": None, "start_ms": None}
        return self.cur

    def flush(self):
        if self.cur and (self.cur.get("text") or self.cur.get("voice_first")):
            self.utter.append(self.cur)
        self.cur = None


class AudioIO:
    """麦克风(16k int16)与译音回放(24k int16)的 raw 流回调, 主测试与自检共用."""

    def __init__(self, run, args):
        import numpy as np
        import sounddevice as sd
        self.np, self.sd, self.run, self.args = np, sd, run, args
        self.state = {"buf": bytearray(), "speaking": False, "sil_ms": 0.0, "ch": 1}
        self.in_cb = self.out_cb = 0
        self.cb_error = None
        self.in_stream = self.out_stream = None

    def _in_cb(self, indata, frames, ts, status):
        try:
            np = self.np
            raw = bytes(indata)
            if self.state["ch"] > 1:
                a = np.frombuffer(raw, np.int16).reshape(-1, self.state["ch"])
                raw = a.mean(axis=1).astype(np.int16).tobytes()
            self.state["buf"].extend(raw)
            rms = float(np.sqrt(np.mean(np.frombuffer(raw, np.int16).astype(np.float64) ** 2)))
            dur = frames / IN_RATE * self.state["ch"] * 1000
            if rms > self.args.vad:
                self.state["sil_ms"] = 0
                self.state["speaking"] = True
            else:
                self.state["sil_ms"] += dur
                if self.state["speaking"] and self.state["sil_ms"] > 300:
                    self.state["speaking"] = False
                    self.run.gate_last = self.run.wall()
            while len(self.state["buf"]) >= CHUNK_SAMPLES * 2:
                self.run.in_q.append(bytes(self.state["buf"][:CHUNK_SAMPLES * 2]))
                del self.state["buf"][:CHUNK_SAMPLES * 2]
            self.in_cb += 1
        except Exception as e:
            import traceback
            self.cb_error = traceback.format_exc()
            print(f"[音频回调错误-in] {e}")

    def _out_cb(self, outdata, frames, ts, status):
        try:
            need = frames * 2
            buf = bytearray(need)
            got = 0
            while got < need and self.run.out_q:
                b = self.run.out_q.popleft()
                n = min(len(b), need - got)
                buf[got:got + n] = b[:n]
                got += n
                if n < len(b):
                    self.run.out_q.appendleft(b[n:])
            outdata[:need] = buf
            self.out_cb += 1
        except Exception as e:
            import traceback
            self.cb_error = self.cb_error or traceback.format_exc()
            print(f"[音频回调错误-out] {e}")

    def _check_device(self, idx, kind):
        if idx is None:
            return
        want = "max_input_channels" if kind == "in" else "max_output_channels"
        try:
            dev = self.sd.query_devices(idx)
        except Exception:
            raise SystemExit(f"设备 {kind}put 编号 {idx} 不存在；耳机可能已断开，"
                             f"先跑 --list-devices 重新确认编号")
        if dev.get(want, 0) < 1:
            raise SystemExit(
                f"设备 {idx}「{dev.get('name')}」没有{('输入' if kind=='in' else '输出')}通道；"
                f"耳机可能已断开或切换了 profile，重连后跑 --list-devices 核对编号")

    def open(self):
        self._check_device(self.args.in_device, "in")
        self._check_device(self.args.out_device, "out")
        try:
            self.in_stream = self.sd.RawInputStream(
                samplerate=IN_RATE, channels=1, dtype="int16", blocksize=1600,
                device=self.args.in_device, callback=self._in_cb)
        except self.sd.PortAudioError as e:
            raise SystemExit(f"打不开输入设备 {self.args.in_device}: {e}\n"
                             f"耳机可能断开，重连后跑 --list-devices 核对编号")
        self.state["ch"] = max(1, self.in_stream.channels)
        try:
            self.out_stream = self.sd.RawOutputStream(
                samplerate=OUT_RATE, channels=1, dtype="int16", blocksize=4800,
                device=self.args.out_device, callback=self._out_cb)
        except self.sd.PortAudioError as e:
            raise SystemExit(f"打不开输出设备 {self.args.out_device}: {e}")
        self.in_stream.start()
        self.out_stream.start()

    def close(self):
        for s in (self.in_stream, self.out_stream):
            if s is not None:
                s.stop()
                s.close()


def pctl(vals, p):
    if not vals:
        return None
    s = sorted(vals)
    return s[min(len(s) - 1, int(len(s) * p))]


def report(run, args, path):
    rows = []
    for u in run.utter:
        if u.get("audio_end_ms") is None or run.t0 is None:
            continue
        end, start = u["audio_end_ms"], (u.get("start_ms") or 0)
        def rel(field, ref):
            return round(u[field] - ref, 1) if u.get(field) is not None else None
        rows.append({
            "src": u["src"][:36], "tgt": u["text"][:36], "dur_ms": round(end - start),
            "src_first_ms": rel("src_first", start),
            "tgt_first_ms": rel("tgt_first", start),
            "tgt_done_ms": rel("tgt_done", end),
            "voice_first_ms": rel("voice_first", start),
            "voice_last_ms": rel("voice_last", end),
            "tts_seconds": round(u["tts_bytes"] / 2 / OUT_RATE, 2),
            "gate_voice_ms": (round(u["voice_first"] - u["gate_end"], 1)
                              if u.get("voice_first") and u.get("gate_end") else None),
        })

    def col(k):
        return [r[k] for r in rows if r.get(k) is not None]

    summary = {"model": args.model, "direction": f"{args.src or 'auto'}->{args.tgt}",
               "modalities": args.modalities, "utterances": len(rows),
               "audio_seconds": round(run.frames * CHUNK_SAMPLES / IN_RATE, 1)}
    print("\n===== 千问实时翻译 延迟统计 (ms) =====")
    print("  「句内」以该句语音起点为基准; 「收尾」以该句语音终点为基准")
    for k, label in [("src_first_ms", "语音开始→原文首包"), ("tgt_first_ms", "语音开始→译文首包"),
                     ("voice_first_ms", "语音开始→译音首包"),
                     ("tgt_done_ms", "语音结束→译文定稿"), ("voice_last_ms", "语音结束→译音收齐"),
                     ("gate_voice_ms", "本地VAD结束→译音首包")]:
        vs = col(k)
        if vs:
            summary[label] = {"P50": round(pctl(vs, .5), 1), "P95": round(pctl(vs, .95), 1),
                              "min": round(min(vs), 1), "max": round(max(vs), 1), "n": len(vs)}
            s = summary[label]
            print(f"  {label:<22} P50={s['P50']:>7}  P95={s['P95']:>7}  "
                  f"min={s['min']:>7}  max={s['max']:>7}  n={s['n']}")
    print(f"  句数={summary['utterances']}  采集时长={summary['audio_seconds']}s")
    if run.error:
        summary["error"] = str(run.error)
        print(f"  错误: {run.error}")
    if args.dump:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"config": {k: v for k, v in vars(args).items()
                                              if k != "api_key"}, "summary": summary,
                                    "rows": rows}, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
        print(f"  报告: {path}")
    for r in rows[:12]:
        print(f"    · {r['src'][:18]:<18} -> {r['tgt'][:22]:<22} 句尾→译音齐 {r['voice_last_ms']}")


async def session(run, args, ws):
    """接收循环 + 发送循环."""
    loop = asyncio.get_running_loop()

    async def recv():
        async for raw in ws:
            ev = json.loads(raw)
            t = ev.get("type")
            run.events.append((round(run.wall()), t))
            if t == "error":
                run.error = ev.get("error") or ev
                run.finished.set()
                return
            if t == "session.created":
                await ws.send(json.dumps(session_update(args)))
                continue
            if t == "session.updated":
                run.ready.set()
                continue
            if t == "input_audio_buffer.speech_started":
                c = run.new_utt()
                c["start_ms"] = ev.get("audio_start_ms", 0)
            elif t == "input_audio_buffer.speech_stopped":
                if run.cur is None:
                    run.cur = run.new_utt()
                run.cur["audio_end_ms"] = ev.get("audio_end_ms")
                g = run.gate_last
                if g is not None and g >= (run.cur.get("start_ms") or 0):
                    run.cur["gate_end"] = g
            elif t == "conversation.item.input_audio_transcription.delta":
                c = run.cur or run.new_utt()
                c["src"] += ev.get("delta") or ev.get("text") or ""
                if c["src_first"] is None:
                    c["src_first"] = run.wall()
            elif t == "conversation.item.input_audio_transcription.completed":
                (run.cur or run.new_utt())["src"] = ev.get("transcript", "")
            elif t in ("response.audio_transcript.delta", "response.audio_transcript.text",
                       "response.text.delta", "response.text.text"):
                c = run.cur or run.new_utt()
                c["text"] += ev.get("delta") or ev.get("text") or ""
                if c["tgt_first"] is None:
                    c["tgt_first"] = run.wall()
            elif t in ("response.audio_transcript.done", "response.text.done"):
                c = run.cur or run.new_utt()
                c["text"] = ev.get("transcript") or ev.get("text") or c["text"]
                c["tgt_done"] = run.wall()
            elif t == "response.audio.delta":
                c = run.cur or run.new_utt()
                now = run.wall()
                if c["voice_first"] is None:
                    c["voice_first"] = now
                c["voice_last"] = now
                data = base64.b64decode(ev.get("delta", ""))
                if data:
                    c["tts_bytes"] += len(data)
                    run.out_q.append(data)
            elif t == "response.done":
                status = (ev.get("response") or {}).get("status")
                if status not in (None, "completed"):
                    run.error = f"response.status={status}"
                run.flush()
            elif t == "session.finished":
                run.finished.set()
                return

    async def send():
        while not run.stop:
            if not run.in_q:
                await asyncio.sleep(0.01)
                continue
            pcm = run.in_q.popleft()
            if run.t0 is None:
                run.t0 = time.perf_counter()
            run.frames += 1
            await ws.send(json.dumps({"type": "input_audio_buffer.append",
                                      "audio": base64.b64encode(pcm).decode("ascii")}))
            if args.turn == "manual" and run.frames % 30 == 0:
                await ws.send(json.dumps({"type": "input_audio_buffer.commit"}))
            q = len(run.in_q)
            if q > 60:
                run.log(f"[警告] 上行积压 {q} 帧 ({q * CHUNK_SAMPLES / IN_RATE:.1f}s)")

    tasks = [asyncio.create_task(recv()), asyncio.create_task(send())]
    try:
        await asyncio.wait_for(run.ready.wait(), timeout=20)
        run.log(f"会话就绪 ({args.model}, {args.src or '自动'}->{args.tgt}, "
                f"{'文本+音频' if args.modalities != 'text' else '仅文本'}); 请开始说话, "
                f"Ctrl-C 结束")
        waited = 0.0
        while waited < args.duration and not run.stop:
            await asyncio.sleep(0.2)
            waited += 0.2
        run.stop = True
        await asyncio.sleep(0.3)
        await ws.send(json.dumps({"type": "session.finish"}))
        run.log("已发送 session.finish, 等待剩余结果…")
        try:
            await asyncio.wait_for(run.finished.wait(), timeout=20)
        except asyncio.TimeoutError:
            run.log("[警告] 未收到 session.finished")
    finally:
        run.stop = True
        for t in tasks:
            t.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        run.flush()


async def main(args):
    import websockets
    if args.list_devices:
        import sounddevice as sd
        print(sd.query_devices())
        return 0
    if args.selftest_audio:
        run = Runner(args, print)
        aio = AudioIO(run, args)
        aio.open()
        print(f"自检 {args.selftest_audio:.0f}s: 输入声道={aio.state['ch']}, "
              f"不连 WebSocket, 只跑音频回调…")
        await asyncio.sleep(args.selftest_audio)
        aio.close()
        secs = args.selftest_audio
        print(f"  输入回调次数={aio.in_cb} (期望≈{secs*IN_RATE/1600:.0f})  "
              f"输出回调次数={aio.out_cb} (期望≈{secs*OUT_RATE/4800:.0f})  "
              f"入队帧数={len(run.in_q)}")
        if aio.cb_error:
            print("  CFFI 回调错误:\n" + aio.cb_error)
            return 2
        if aio.in_cb < 1 or aio.out_cb < 1:
            print("  失败: 回调未触发 (设备可能被占用)")
            return 2
        print("  PASS: 音频回调正常, 无 CFFI 错误")
        return 0
    if not args.api_key:
        sys.exit("缺少 API Key: 设 DASHSCOPE_API_KEY 或 --api-key")
    url = api_url(args)
    run = Runner(args, print)
    t_conn = time.perf_counter()
    hdr = {"Authorization": f"Bearer {args.api_key}"}
    async with websockets.connect(url, additional_headers=hdr, max_size=None,
                                  open_timeout=20) as ws:
        if args.probe:
            print(f"建连成功 {(time.perf_counter() - t_conn) * 1000:.0f}ms, 等待 session.created…")
            for _ in range(3):
                ev = json.loads(await asyncio.wait_for(ws.recv(), 15))
                print(" ", ev.get("type"), json.dumps(ev.get("session") or {}, ensure_ascii=False)[:400])
                if ev.get("type") == "error":
                    return 2
            return 0
        conn_ms = (time.perf_counter() - t_conn) * 1000

        if args.replay:
            import wave
            with wave.open(str(args.replay), "rb") as w:
                assert (w.getframerate(), w.getnchannels(), w.getsampwidth()) == (IN_RATE, 1, 2), \
                    "需要 16k/mono/16bit WAV"
                task = asyncio.create_task(session(run, args, ws))
                while True:
                    chunk = w.readframes(CHUNK_SAMPLES)
                    if not chunk:
                        break
                    while len(run.in_q) > 20:      # 实时节奏
                        await asyncio.sleep(0.02)
                    run.in_q.append(chunk)
                    await asyncio.sleep(CHUNK_SAMPLES / IN_RATE)
                run.stop = True
                await task
        else:
            aio = AudioIO(run, args)
            task = asyncio.create_task(session(run, args, ws))
            aio.open()
            print(f"建连 {conn_ms:.0f}ms  输入声道={aio.state['ch']}")
            try:
                await task
            finally:
                aio.close()
                if aio.cb_error:
                    run.error = aio.cb_error
    out = HERE / "results" / f"m0-qwen-{time.strftime('%Y%m%d-%H%M%S')}.json"
    report(run, args, out)
    return 0 if not run.error else 2


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--family", default="3.8", choices=["3.5", "3.8"], help="协议族")
    ap.add_argument("--model", default=None)
    ap.add_argument("--api-key", default=None)
    ap.add_argument("--url", default=None)
    ap.add_argument("--workspace-id", default=os.environ.get("DASHSCOPE_WORKSPACE", ""))
    ap.add_argument("--region", default="cn-beijing",
                    choices=["cn-beijing", "ap-southeast-1"])
    ap.add_argument("--src", default="", help="源语种, 留空自动 (仅 3.5 生效)")
    ap.add_argument("--tgt", default="en")
    ap.add_argument("--modalities", default="voice", choices=["text", "voice"])
    ap.add_argument("--voice", default="")
    ap.add_argument("--voice-clone", default="", choices=["", "never", "once", "always"],
                    help="once=单人音色复刻, always=跟随发言人")
    ap.add_argument("--turn", default="vad", choices=["vad", "manual"])
    ap.add_argument("--hotwords", default="", help="JSON: {\"词\": \"译法\"}")
    ap.add_argument("--duration", type=float, default=60)
    ap.add_argument("--vad", type=float, default=150.0)
    ap.add_argument("--in-device", default=None, type=lambda v: int(v) if v.isdigit() else v)
    ap.add_argument("--out-device", default=None, type=lambda v: int(v) if v.isdigit() else v)
    ap.add_argument("--replay", type=pathlib.Path, default=None, help="用 WAV 文件代替麦克风")
    ap.add_argument("--probe", action="store_true")
    ap.add_argument("--selftest-audio", type=float, default=0,
                    help="只跑音频回调 N 秒, 不连 WebSocket, 验证无 CFFI 错误")
    ap.add_argument("--dump", action="store_true", default=True)
    ap.add_argument("--list-devices", action="store_true")
    args = ap.parse_args()
    load_env()
    args.api_key = args.api_key or os.environ.get("DASHSCOPE_API_KEY", "")
    args.model = args.model or MODELS[args.family]
    args.modalities = "text" if args.modalities == "text" else "text+audio"
    if not args.api_key:
        sys.exit("缺少 API Key: 设 DASHSCOPE_API_KEY 或 --api-key")
    args.hotwords = json.loads(args.hotwords) if args.hotwords else {}
    sys.exit(asyncio.run(main(args)) or 0)
