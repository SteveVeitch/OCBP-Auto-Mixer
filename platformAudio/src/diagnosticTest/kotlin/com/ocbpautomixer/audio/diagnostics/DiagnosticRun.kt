package com.ocbpautomixer.audio.diagnostics

import java.io.File
import kotlinx.serialization.json.*

object DiagnosticRun {
    fun case(root: File, runId: String, name: String): File {
        require(runId.matches(Regex("[A-Za-z0-9_-]{8,100}")))
        val out = File(root, "$runId/$name")
        check(!out.exists()) { "Refusing stale diagnostic case: $out" }
        check(out.mkdirs())
        File(out, "identity.json").writeText(buildJsonObject {
            put("runId", runId); put("case", name)
        }.toString())
        return out
    }
}
