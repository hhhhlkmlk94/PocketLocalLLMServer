package com.localapi.llmserver.model

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

object LocalModelScanner {
    private const val MAX_SCAN_DEPTH = 4

    fun defaultScanFolders(): List<String> {
        val extRoot = Environment.getExternalStorageDirectory()
        return listOf(
            File(extRoot, "Models").absolutePath,
            File(extRoot, "Download").absolutePath,
            File(extRoot, "LLM").absolutePath,
            File(extRoot, "Documents/Models").absolutePath
        )
    }

    fun resolveTreeUriToPath(treeUri: Uri): String? {
        if (treeUri.authority != "com.android.externalstorage.documents") return null
        val docId = runCatching {
            if (DocumentsContract.isTreeUri(treeUri)) {
                DocumentsContract.getTreeDocumentId(treeUri)
            } else {
                DocumentsContract.getDocumentId(treeUri)
            }
        }.getOrNull() ?: return null

        val parts = docId.split(':', limit = 2)
        if (parts.size == 2 && parts[0].equals("primary", ignoreCase = true)) {
            val rel = parts[1].trimStart('/')
            val root = Environment.getExternalStorageDirectory()
            return if (rel.isEmpty()) root.absolutePath else File(root, rel).absolutePath
        }
        return null
    }

    fun scanModels(folders: List<String>): List<GgufModelInfo> {
        val discoveredFiles = mutableListOf<File>()
        val visitedDirs = mutableSetOf<String>()

        for (folderPath in folders.distinct()) {
            val dir = File(folderPath)
            if (dir.isDirectory && dir.canRead()) {
                collectGgufFiles(dir, 0, visitedDirs, discoveredFiles)
            }
        }

        val uniqueFiles = discoveredFiles
            .distinctBy { file -> runCatching { file.canonicalPath }.getOrElse { file.absolutePath } }
            .filter { it.isFile && it.length() > 0L }

        val grouped = linkedMapOf<String, MutableList<File>>()
        val singles = mutableListOf<File>()

        for (file in uniqueFiles) {
            val shard = GgufInspector.parseSplitShard(file.name)
            if (shard != null) {
                val groupKey = "${file.parentFile?.absolutePath.orEmpty()}/${shard.baseKey}#${shard.total}"
                grouped.getOrPut(groupKey) { mutableListOf() } += file
            } else {
                singles += file
            }
        }

        val results = mutableListOf<GgufModelInfo>()
        for (file in singles) {
            results += GgufInspector.inspectFile(file)
        }
        for ((_, shards) in grouped) {
            val sorted = shards.sortedBy { GgufInspector.parseSplitShard(it.name)?.index ?: Int.MAX_VALUE }
            val first = sorted.first()
            val totalSize = sorted.sumOf { it.length() }
            val expectedTotal = GgufInspector.parseSplitShard(first.name)?.total ?: sorted.size
            results += GgufInspector.inspectFile(
                file = first,
                allShardsTotalBytes = totalSize,
                foundShardCount = sorted.size,
                expectedShardCount = expectedTotal
            )
        }

        return results.sortedBy { it.displayName.lowercase() }
    }

    private fun collectGgufFiles(
        dir: File,
        depth: Int,
        visitedDirs: MutableSet<String>,
        out: MutableList<File>
    ) {
        if (depth > MAX_SCAN_DEPTH) return
        val canonical = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
        if (!visitedDirs.add(canonical)) return

        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory && child.canRead() && !child.name.startsWith(".")) {
                collectGgufFiles(child, depth + 1, visitedDirs, out)
            } else if (child.isFile && child.name.endsWith(".gguf", ignoreCase = true)) {
                out += child
            }
        }
    }
}
