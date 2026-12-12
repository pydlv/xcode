package org.giraffemail.xcode.intellij.lang

import com.intellij.lang.Language
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

object ProofLanguage : Language("Proof")

object ProofIcons {
    @JvmField
    val FILE: Icon = IconLoader.getIcon("/icons/proof.svg", ProofIcons::class.java)
}

class ProofFileType private constructor() : LanguageFileType(ProofLanguage) {
    override fun getName(): String = "Proof"
    override fun getDescription(): String = "Xcode tactic proof file"
    override fun getDefaultExtension(): String = "proof"
    override fun getIcon(): Icon = ProofIcons.FILE

    companion object {
        @JvmField
        val INSTANCE = ProofFileType()
    }
}
