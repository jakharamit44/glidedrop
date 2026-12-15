package io.github.jakharamit44.glidedrop

import java.io.File

expect fun platformAvailableStorageBytes(destDir: File, context: Any?): Long?
