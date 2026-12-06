package com.maxrave.data.repository

/**
 * True on Apple platforms where playback runs on AVPlayer/AVQueuePlayer, which natively decodes
 * MP4/AAC (`audio/mp4`, `video/mp4`) and HLS (`.m3u8`) but rejects WebM/Opus (`audio/webm`).
 */
internal expect fun preferAvFoundationFormats(): Boolean
