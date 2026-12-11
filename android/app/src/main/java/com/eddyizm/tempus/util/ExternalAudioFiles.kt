package com.eddyizm.tempus.util

import androidx.documentfile.provider.DocumentFile

/**
 * Every file under the selected download folder, subfolders included. The folder index and the
 * name cache both read through here, so a file is either seen by both or by neither.
 */
object ExternalAudioFiles {
    private const val MAX_DEPTH = 6

    @JvmStatic
    fun files(root: DocumentFile): List<DocumentFile> {
        val found = ArrayList<DocumentFile>()
        collect(root, 0, found)
        return found
    }

    private fun collect(directory: DocumentFile, depth: Int, found: MutableList<DocumentFile>) {
        val children = runCatching { directory.listFiles().filterNotNull() }.getOrDefault(emptyList())
        for (child in children) {
            if (child.isDirectory) {
                if (depth < MAX_DEPTH) collect(child, depth + 1, found)
            } else {
                found += child
            }
        }
    }
}
