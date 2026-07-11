package dev.akasha.core.model

/** Installation state of the bundled offline speech-recognition model. */
enum class LocalAsrModelState {
    NotInstalled,
    WaitingForWifi,
    Downloading,
    Ready,
    Failed,
}
