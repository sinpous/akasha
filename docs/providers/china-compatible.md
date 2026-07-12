# Mainland China provider configuration

Verified against provider-owned documentation on 2026-07-12.

## Full Chat, ASR, and TTS profile

SiliconFlow currently exposes all three OpenAI-style routes used by Akasha under
one HTTPS base URL:

```text
Base URL:  https://api.siliconflow.cn/v1
Kinds:     Chat, ASR, TTS
Chat:      Qwen/Qwen2.5-7B-Instruct (or another current model returned by /models)
ASR:       FunAudioLLM/SenseVoiceSmall
TTS:       FunAudioLLM/CosyVoice2-0.5B
Voice:     FunAudioLLM/CosyVoice2-0.5B:anna
```

The SiliconFlow template preselects all three capabilities and fills the current
ASR/TTS defaults. Enter a SiliconFlow API key, choose a current chat model after
the connection test loads `/models`, then save the profile and select it in
Routing policy.

Akasha sends `sample_rate=24000` for PCM TTS so returned bytes match the playback
clock. A provider that rejects this optional field is retried without it and the
capability result is cached by provider ID; there is no hostname/vendor branch.

Authoritative route documentation:

- [Chat completions](https://docs.siliconflow.cn/cn/api-reference/chat-completions/chat-completions)
- [Audio transcriptions](https://docs.siliconflow.cn/cn/api-reference/audio/create-audio-transcriptions)
- [Text to speech](https://docs.siliconflow.cn/cn/api-reference/audio/create-speech)

Model availability and billing can change. Treat the model list returned for
your account as authoritative rather than relying indefinitely on example IDs.

## Versioned API roots

Most OpenAI-compatible services use a root ending in `/v1`, but the version is
part of the provider URL rather than an Akasha constant. For example, Zhipu's
[official OpenAI SDK guide](https://docs.bigmodel.cn/cn/guide/develop/openai/introduction)
uses `https://open.bigmodel.cn/api/paas/v4/`. Akasha accepts a terminal `/vN`
version segment, with or without the trailing slash, and appends provider-neutral
paths such as `chat/completions` without rewriting the version.

## Extra headers

Use extra headers only for provider metadata such as tenant, referrer, or title
fields. Do not add `Authorization`: Akasha derives it from the encrypted API key
and applies the same value to model discovery, connection-test fallback, and
runtime traffic. Header names are case-insensitively unique; malformed names,
line breaks, and excessive values are rejected before a probe or profile write.

## Optional realtime ASR

If an OpenAI-compatible provider publishes a realtime transcription WebSocket,
enable the ASR capability and enter that endpoint in **Realtime ASR WebSocket
URL**. Public endpoints must use `wss://`; `ws://` is accepted only for local,
private, or explicitly allowed Debug hosts. Leave the field blank for the
standard VAD-segmented `/audio/transcriptions` path.

Akasha attempts the realtime socket first and automatically falls back to the
multipart transcription route when the handshake, stream, or final event
fails. **Test connection** continues to probe the standard HTTP route, so a
successful probe does not claim that an optional realtime endpoint exists.

## Chat-only gateway example

For the supplied test gateway, use this only when testing a Debug build:

```text
Base URL: http://ag.chaoxi.online:3001/v1
Kind:     Chat
```

Enter its API key and a chat model supported by that gateway. Based on the route
list supplied for the project, `/chat/completions`, `/responses`, `/messages`,
and `/embeddings` are available, but Akasha currently uses only
`/chat/completions`. Connection testing first tries `/models`; when that route
is unavailable and a Chat model has been entered, it automatically sends a
fixed one-token `/chat/completions` probe instead. The list does not establish
support for `/audio/transcriptions` or `/audio/speech`, so do not mark ASR/TTS
capabilities unless those routes are separately verified.

Public cleartext HTTP is intentionally rejected in Release builds. The Debug
channel has a narrow exception for this test host; production deployment must
put the gateway behind HTTPS.
