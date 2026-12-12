package org.giraffemail.xcode.intellij.editor

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.VirtualFile
import org.giraffemail.xcode.intellij.lang.ProofFileType

/**
 * Registers project-scoped listeners for opening and editing `.proof` files so
 * [ProofGoalService] automatically updates inline goal annotations and Lean
 * diagnostics without requiring manual user actions.
 */
class ProofProjectActivity : ProjectActivity {

    override suspend fun execute(project: Project) {
        val service = ProofGoalService.getInstance(project)

        // Listen for edits to `.proof` documents open in this project (ignoring
        // LightVirtualFile completion copies and editors belonging to other projects)
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(
            object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    if (project.isDisposed) return
                    val vFile = FileDocumentManager.getInstance().getFile(event.document) ?: return
                    if (!vFile.isValid || !vFile.isInLocalFileSystem || vFile.fileType != ProofFileType.INSTANCE) {
                        return
                    }
                    if (EditorFactory.getInstance().getEditors(event.document, project).isEmpty()) {
                        return
                    }
                    service.scheduleAnalysis(vFile, event.document.text, delayMs = 350)
                }
            },
            service
        )

        // Listen for `.proof` files being opened
        project.messageBus.connect(service).subscribe(
            FileEditorManagerListener.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener {
                override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
                    if (project.isDisposed) return
                    val text = ReadAction.compute<String?, RuntimeException> {
                        if (!file.isValid || !file.isInLocalFileSystem || file.fileType != ProofFileType.INSTANCE) {
                            return@compute null
                        }
                        FileDocumentManager.getInstance().getDocument(file)?.text
                    } ?: return
                    service.scheduleAnalysis(file, text, delayMs = 100)
                }
            }
        )

        // Trigger initial analysis for any `.proof` files already open on project startup
        val initialProofFiles = ReadAction.compute<List<Pair<VirtualFile, String>>, RuntimeException> {
            if (project.isDisposed) return@compute emptyList()
            FileEditorManager.getInstance(project).openFiles
                .filter { it.isValid && it.isInLocalFileSystem && it.fileType == ProofFileType.INSTANCE }
                .mapNotNull { file ->
                    val text = FileDocumentManager.getInstance().getDocument(file)?.text ?: return@mapNotNull null
                    file to text
                }
        }
        initialProofFiles.forEach { (file, text) ->
            service.scheduleAnalysis(file, text, delayMs = 100)
        }
    }
}
