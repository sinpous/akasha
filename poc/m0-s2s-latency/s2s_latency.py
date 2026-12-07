#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""M0 技术验证: 豆包同声传译大模型 端到端延迟测量 (开发计划 11.3 节).

链路: Windows 麦克风(16k/16bit/mono) -> WebSocket protobuf -> 豆包 AST v2
      -> 字幕事件 + 译文语音(24k/32bit-f32) -> 耳机回放 -> 输出延迟统计.

用法:
    set DOUBAO_API_KEY=*** && python s2s_latency.py --src zh --tgt en --duration 30
    python s2s_latency.py --list          # 查看音频设备
    proto 源出 TransEcho (MIT, Copyright (c) 2026 wangxin), 首次运行自动编译.
"""
import argparse
import asyncio
import json
import os
import pathlib
import queue
import subprocess
import sys
import time
import uuid

HERE = pathlib.Path(__file__).resolve().parent
GEN = HERE / "gen"
WS_URL = "wss://openspeech.bytedance.com/api/v4/ast/v2/translate"
RESOURCE_ID = "volc.service_type.10053"

IN_RATE, OUT_RATE, FRAME_MS = 16000, 24000, 80
FRAME_SAMPLES = IN_RATE * FRAME_MS // 1000  # 1280

EV = {  # events.proto
    "StartSession": 100, "FinishSession": 102,
    "SessionStarted": 150, "SessionFinished": 152, "SessionFailed": 153,
    "UsageResponse": 154, "TaskRequest": 200, "AudioMuted": 250,
    "TTSSentenceStart": 350, "TTSSentenceEnd": 351, "TTSResponse": 352,
    "SourceSubtitleStart": 650, "SourceSubtitleResponse": 651, "SourceSubtitleEnd": 652,
    "TranslationSubtitleStart": 653, "TranslationSubtitleResponse": 654,
    "TranslationSubtitleEnd": 655,
}


def ensure_pb2():
    if any(GEN.rglob("*_pb2.py")):
        return
    GEN.mkdir(exist_ok=True)
    subprocess.run([
        sys.executable, "-m", "grpc_tools.protoc",
        f"-I{HERE / 'proto'}", f"--python_out={GEN}",
        "common/events.proto", "common/rpcmeta.proto",
        "products/understanding/base/au_base.proto",
        "products/understanding/ast/ast_service.proto",
    ], check=True)


ensure_pb2()
sys.path.insert(0, str(GEN))
from products.understanding.ast import ast_service_pb2 as pb  # noqa: E402


def start_session_msg(args, session_id, conn_id):
    req = pb.TranslateRequest()
    req.event = EV["StartSession"]
    m = req.request_meta
    m.resource_id = args.resource_id
    m.connection_id = conn_id
    m.session_id = session_id
    m.endpoint = args.resource_id
    sa = req.source_audio
    sa.format, sa.codec, sa.rate, sa.bits, sa.channel = "wav", "raw", IN_RATE, 16, 1
    req.user.platform = "windows"
    if args.mode == "s2s":
        ta = req.target_audio
        ta.format, ta.rate, ta.bits, ta.channel = "pcm", OUT_RATE, 32, 1
    req.request.mode = args.mode
    req.request.source_language = args.src
    req.request.target_language = args.tgt
    if args.speaker:
        req.request.speaker_id = args.speaker
    if args.hotwords:
        req.request.corpus.hot_words_list.extend(args.hotwords.split(","))
    return req.SerializeToString()


def audio_frame_msg(pcm_bytes, session_id, conn_id, seq):
    req = pb.TranslateRequest()
    req.event = EV["TaskRequest"]
    m = req.request_meta
    m.connection_id = conn_id
    m.session_id = session_id
    m.sequence = seq
    req.source_audio.binary_data = pcm_bytes
    return req.SerializeToString()


def finish_msg(session_id, conn_id, seq):
    req = pb.TranslateRequest()
    req.event = EV["FinishSession"]
    m = req.request_meta
    m.connection_id = conn_id
    m.session_id = session_id
    m.sequence = seq
    return req.SerializeToString()


class Poc:
    def __init__(self, args):
        self.args = args
        self.t0 = None                 # 首帧音频的墙钟基准
        self.events = []               # (rel_ms, name, detail)
        self.utterances = []           # 按 TranslationSubtitleEnd 切句
        self.cur = None                # 当前句计时器
        self.frame_q = queue.Queue()
        self.out_q = queue.Queue(maxsize=2000)
        self.seq = 1
        self.stop = asyncio.Event()
        self.frames_sent = 0
        self.bytes_received = 0
        self.mic = None
        self.log = print if not args.quiet else (lambda *a, **k: None)

    def mark(self, name, **detail):
        rel = (time.perf_counter() - self.t0) * 1000 if self.t0 else 0
        self.events.append((rel, name, detail))
        line = f"[{rel:9.0f}ms] {name}"
        for k, v in detail.items():
            if v not in ("", None):
                line += f"  {k}={v}"
        self.log(line)


# ---------------- 音频输入 ----------------

import numpy as np          # noqa: E402
import sounddevice as sd    # noqa: E402


class Mic:
    """采集 16k int16, 聚成 80ms 帧, 同时做能量 VAD 记录说话起止."""

    def __init__(self, poc, device):
        self.poc = poc
        self.buf = bytearray()
        self.speaking = False
        self.sil_ms = 0.0
        self.gate_end_ms = None   # 本地判定的一次"说话结束"时刻(相对 t0)

        def cb(indata, frames, t, status):
            raw = bytes(indata)
            self.buf.extend(raw)
            rms = float(np.sqrt(np.mean(np.frombuffer(raw, np.int16).astype(np.float64) ** 2)))
            dur = frames / IN_RATE * 1000
            if rms > poc.args.vad:
                self.sil_ms = 0
                if not self.speaking:
                    self.speaking = True
            else:
                self.sil_ms += dur
                if self.speaking and self.sil_ms > 300:
                    self.speaking = False
                    now = (time.perf_counter() - poc.t0) * 1000 if poc.t0 else 0
                    self.gate_end_ms = now
            while len(self.buf) >= FRAME_SAMPLES * 2:
                poc.frame_q.put(bytes(self.buf[:FRAME_SAMPLES * 2]))
                del self.buf[:FRAME_SAMPLES * 2]

        self.stream = sd.RawInputStream(samplerate=IN_RATE, channels=1, dtype="int16",
                                        blocksize=int(IN_RATE * 0.02), device=device,
                                        callback=cb)


class Speaker:
    def __init__(self, poc, device):
        self.poc = poc

        def cb(outdata, frames, t, status):
            need = frames * 4  # f32
            buf = bytearray(need)
            got = 0
            while got < need:
                try:
                    chunk = poc.out_q.get_nowait()
                except queue.Empty:
                    break
                b = chunk.tobytes() if hasattr(chunk, "tobytes") else bytes(chunk)
                n = min(len(b), need - got)
                buf[got:got + n] = b[:n]
                got += n
                if n < len(b):
                    try:
                        poc.out_q.put_nowait(chunk[n:])
                    except queue.Full:
                        pass
                if poc.cur is not None and poc.cur.get("tts_first") is None:
                    poc.cur["tts_first"] = (time.perf_counter() - poc.t0) * 1000
            outdata[:need] = buf

        self.stream = sd.RawOutputStream(samplerate=OUT_RATE, channels=1, dtype="float32",
                                         blocksize=int(OUT_RATE * 0.02), device=device,
                                         callback=cb)


# ---------------- 核心会话 ----------------

async def run(poc):
    import websockets
    args = poc.args
    conn_id, session_id = str(uuid.uuid4()), str(uuid.uuid4())
    t_conn = time.perf_counter()
    async with websockets.connect(
        WS_URL, max_size=None, open_timeout=15, close_timeout=5,
        additional_headers={"X-Api-Key": args.api_key,
                            "X-Api-Resource-Id": args.resource_id,
                            "X-Api-Connect-Id": conn_id},
    ) as ws:
        await ws.send(start_session_msg(args, session_id, conn_id))
        started = asyncio.get_running_loop().create_future()

        async def sender():
            while not poc.stop.is_set():
                try:
                    frame = await asyncio.to_thread(poc.frame_q.get, True, 0.2)
                except queue.Empty:
                    continue
                if poc.t0 is None:
                    poc.t0 = time.perf_counter()
                    poc.log(f"音频时钟基准建立 t0, 连接耗时 {(time.perf_counter() - t_conn) * 1000:.0f}ms")
                await ws.send(audio_frame_msg(frame, session_id, conn_id, poc.seq))
                poc.seq += 1
                poc.frames_sent += 1
                # 发送节奏即采集节奏; 队列积压说明网络跟不上
                qn = poc.frame_q.qsize()
                if qn > 50:  # >4s 积压
                    poc.mark("BACKPRESSURE", queue=qn)

        async def receiver():
            while not poc.stop.is_set():
                try:
                    data = await asyncio.wait_for(ws.recv(), timeout=1.0)
                except asyncio.TimeoutError:
                    continue
                resp = pb.TranslateResponse()
                resp.ParseFromString(data)
                code = resp.response_meta.status_code if resp.response_meta else 0
                if code not in (0, 20000000):
                    poc.mark("SERVER_ERROR", code=code, msg=resp.response_meta.message)
                    poc.stop.set()
                    return
                if resp.event == EV["SessionStarted"]:
                    if not started.done():
                        started.set_result(True)
                    continue
                if resp.event == EV["SourceSubtitleResponse"]:
                    if poc.cur is None:
                        poc.new_utterance()
                    if not poc.cur.get("src_first"):
                        poc.cur["src_first"] = (time.perf_counter() - poc.t0) * 1000
                    poc.cur["src_text"] = resp.text
                elif resp.event == EV["TranslationSubtitleResponse"]:
                    if poc.cur is None:
                        poc.new_utterance()
                    if not poc.cur.get("tgt_first"):
                        poc.cur["tgt_first"] = (time.perf_counter() - poc.t0) * 1000
                    poc.cur["tgt_text"] = resp.text
                elif resp.event == EV["TranslationSubtitleEnd"]:
                    if poc.cur is None:
                        poc.new_utterance()
                    poc.cur["tgt_end_ms"] = (time.perf_counter() - poc.t0) * 1000
                    poc.cur["audio_end_ms"] = resp.end_time
                    poc.cur["gate_end_ms"] = poc.mic.gate_end_ms if poc.mic else None
                    poc.log(f"  ── 句 #{len(poc.utterances) + 1} 译文字幕定稿 「{poc.cur.get('tgt_text', '')[:40]}」")
                elif resp.event == EV["TTSSentenceEnd"]:
                    if poc.cur is not None:
                        poc.utterances.append(poc.cur)
                        poc.cur = None
                elif resp.event == EV["TTSResponse"] and resp.data:
                    if poc.cur is None:
                        poc.new_utterance()
                    poc.bytes_received += len(resp.data)
                    arr = np.frombuffer(resp.data[:len(resp.data) // 4 * 4], dtype=np.float32)
                    try:
                        poc.out_q.put_nowait(arr)
                    except queue.Full:
                        pass
                elif resp.event == EV["SessionFinished"]:
                    poc.stop.set()
                    return

        def new_utterance(p):
            p.cur = {"t0_utter": (time.perf_counter() - p.t0) * 1000}
            return p.cur
        poc.new_utterance = lambda: new_utterance(poc)

        snd = asyncio.create_task(sender())
        rcv = asyncio.create_task(receiver())
        await asyncio.wait_for(started, timeout=15)
        poc.log("SessionStarted, 开始说话 (Ctrl-C 结束)")
        try:
            await asyncio.wait_for(poc.stop.wait(), timeout=args.duration)
        except asyncio.TimeoutError:
            pass
        await ws.send(finish_msg(session_id, conn_id, poc.seq))
        try:
            await asyncio.wait_for(rcv, timeout=8)
        except asyncio.TimeoutError:
            pass
        snd.cancel()
        for t in (snd, rcv):
            t.cancel()
        await asyncio.gather(t, return_exceptions=True)


def pctl(values, p):
    if not values:
        return float("nan")
    s = sorted(values)
    return s[min(len(s) - 1, int(len(s) * p))]


def report(poc, path):
    rows = []
    for u in poc.utterances:
        a = u.get("audio_end_ms")
        if a is None:
            continue
        rows.append({
            "src": u.get("src_text", "")[:30], "tgt": u.get("tgt_text", "")[:30],
            "src_first_ms": round(u["src_first"] - a, 1) if "src_first" in u else None,
            "tgt_first_ms": round(u["tgt_first"] - a, 1) if "tgt_first" in u else None,
            "tgt_final_ms": round(u["tgt_end_ms"] - a, 1) if "tgt_end_ms" in u else None,
            "voice_ms": round(u["tts_first"] - a, 1) if "tts_first" in u else None,
            "gate_voice_ms": round(u["tts_first"] - u["gate_end_ms"], 1)
            if "tts_first" in u and u.get("gate_end_ms") else None,
        })
    def col(k):
        return [r[k] for r in rows if r.get(k) is not None]
    summary = {"utterances": len(rows)}
    for k, label in [("src_first_ms", "源字幕首包"), ("tgt_first_ms", "译文首包"),
                     ("tgt_final_ms", "译文定稿"), ("voice_ms", "译文语音起播"),
                     ("gate_voice_ms", "语音结束→起播(本地VAD基准)")]:
        vs = col(k)
        if vs:
            summary[label] = {"P50": round(pctl(vs, 0.5), 1), "P95": round(pctl(vs, 0.95), 1),
                              "n": len(vs)}
    out = {"config": {k: v for k, v in vars(poc.args).items() if k != "api_key"},
           "summary": summary, "rows": rows,
           "frames_sent": poc.frames_sent, "tts_audio_kb": poc.bytes_received // 1024}
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding="utf-8")
    print("\n===== 延迟统计 (相对服务端句尾 end_time, 单位 ms) =====")
    for label in ("源字幕首包", "译文首包", "译文定稿", "译文语音起播", "语音结束→起播(本地VAD基准)"):
        if label in summary:
            s = summary[label]
            print(f"  {label:<24} P50={s['P50']:>7}  P95={s['P95']:>7}  n={s['n']}")
    print(f"  句数={len(rows)}  上行帧={poc.frames_sent}  译文音频={poc.bytes_received // 1024}KB")
    print(f"  报告: {path}")
    print("注: voice_ms 未含声卡输出缓冲(约一帧40ms+驱动延迟); gate 基准含 VAD 300ms 挂起.")


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--api-key", default=os.environ.get("DOUBAO_API_KEY", ""))
    ap.add_argument("--resource-id", default=RESOURCE_ID)
    ap.add_argument("--mode", default="s2s", choices=["s2s", "s2t"])
    ap.add_argument("--src", default="zh")
    ap.add_argument("--tgt", default="en")
    ap.add_argument("--speaker", default="", help="豆包音色 ID, 留空用默认")
    ap.add_argument("--hotwords", default="", help="逗号分隔热词")
    ap.add_argument("--duration", type=float, default=60)
    ap.add_argument("--vad", type=float, default=150.0, help="本地 VAD RMS 阈值")
    ap.add_argument("--in-device", default=None)
    ap.add_argument("--out-device", default=None)
    ap.add_argument("--quiet", action="store_true")
    ap.add_argument("--list", action="store_true")
    args = ap.parse_args()

    if args.list:
        print(sd.query_devices())
        return
    if not args.api_key:
        sys.exit("缺少 API Key: 设置环境变量 DOUBAO_API_KEY 或使用 --api-key")

    poc = Poc(args)
    mic = Mic(poc, args.in_device)
    poc.mic = mic
    spk = Speaker(poc, args.out_device)
    with mic.stream, spk.stream:
        try:
            await run(poc)
        finally:
            poc.t0 = poc.t0 or time.perf_counter()
    ts = time.strftime("%Y%m%d-%H%M%S")
    report(poc, HERE / "results" / f"m0-{ts}.json")


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        print("\n中断退出")
