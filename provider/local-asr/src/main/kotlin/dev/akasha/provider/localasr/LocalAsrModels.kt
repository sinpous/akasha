package dev.akasha.provider.localasr

/** Verified official model descriptors supported by the local ASR implementation. */
object LocalAsrModels {
    /** 14M-parameter int8 Chinese Zipformer mobile model. */
    val ZIPFORMER_ZH_14M_MOBILE = ModelDescriptor(
        id = "sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23-mobile",
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23-mobile.tar.bz2",
        sha256 = "d394cab72b17f788b8b09ffc610f5f070e610fecf022eedca2eae9e38be4f20a",
        requiredFiles = setOf(
            SherpaStreamingRecognizerEngine.ENCODER,
            SherpaStreamingRecognizerEngine.DECODER,
            SherpaStreamingRecognizerEngine.JOINER,
            SherpaStreamingRecognizerEngine.TOKENS,
        ),
    )
}
