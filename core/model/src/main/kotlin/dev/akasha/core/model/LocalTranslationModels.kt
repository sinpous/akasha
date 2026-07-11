package dev.akasha.core.model

/** Availability of the operating system's on-device Chinese-to-English model. */
enum class LocalTranslationModelState {
    Unavailable,
    AvailableToDownload,
    Downloading,
    Ready,
}
