package org.giraffemail.xcode.leanparser

import org.giraffemail.xcode.ast.AstNode
import org.giraffemail.xcode.ast.AstParseException
import org.giraffemail.xcode.ast.NativeMetadata

/**
 * Lean is a target-only language in xcode: proof ASTs can be generated as
 * Lean (see [LeanGenerator]), but Lean source is not parsed. This stub exists
 * so Lean can be registered in the CLI's language table; using it as a
 * source language fails with a clear message instead of a missing entry.
 */
object LeanParser {

    fun parseWithNativeMetadata(code: String, metadataPart: List<NativeMetadata>): AstNode {
        throw AstParseException(
            "Lean is a target-only language in xcode: it can be generated from a proof, but not parsed."
        )
    }
}
