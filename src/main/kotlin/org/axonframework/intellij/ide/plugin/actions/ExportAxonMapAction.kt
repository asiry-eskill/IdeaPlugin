package org.axonframework.intellij.ide.plugin.actions

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiMethod
import java.io.File
import kotlinx.serialization.json.*
import org.axonframework.intellij.ide.plugin.api.Handler
import org.axonframework.intellij.ide.plugin.api.MessageCreator
import org.axonframework.intellij.ide.plugin.resolving.handlers.types.DeadlineHandler
import org.axonframework.intellij.ide.plugin.resolving.handlers.types.EventHandler
import org.axonframework.intellij.ide.plugin.resolving.handlers.types.EventSourcingHandler
import org.axonframework.intellij.ide.plugin.resolving.handlers.types.SagaEventHandler
import org.axonframework.intellij.ide.plugin.util.containingClassFqn
import org.axonframework.intellij.ide.plugin.util.creatorResolver
import org.axonframework.intellij.ide.plugin.util.handlerResolver
import org.axonframework.intellij.ide.plugin.util.toQualifiedName
import org.jetbrains.uast.getContainingUMethod
import org.jetbrains.uast.toUElement

class ExportAxonMapAction : AnAction("Export Axon Map", "Export Axon command → handler/creator map", null) {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val resultJson = buildExport(project)
        writeJsonFile(project, resultJson)
    }

    private fun buildExport(project: Project): JsonObject {
        val handlers = project.handlerResolver().findAllHandlers()
        val handlersByMessage = mutableMapOf<String, MutableList<Handler>>()

        for (handler in handlers) {
            handlersByMessage.getOrPut(handler.payload) { mutableListOf() }.add(handler)
        }

        val export = handlersByMessage.mapValues { (messageFqName, messageHandlers) ->
            val creators = project.creatorResolver().getCreatorsForPayload(messageFqName)
            JsonObject(mapOf(
                "handlers" to JsonArray(messageHandlers.map { handlerToJson(it) }),
                "creators" to JsonArray(creators.mapNotNull { creatorToJson(it) })
            ))
        }

        return JsonObject(export)
    }

    private fun handlerToJson(handler: Handler): JsonObject {
        val psiMethod = handler.element as? PsiMethod
        val map = mutableMapOf<String, JsonElement>(
            "file" to JsonPrimitive(handler.element.containingFile.virtualFile.path),
            "class" to JsonPrimitive(psiMethod?.containingClassFqn() ?: ""),
            "method" to JsonPrimitive(psiMethod?.name ?: ""),
            "payload" to JsonPrimitive(handler.payload),
            "handlerType" to JsonPrimitive(handler.handlerType.name),
            "messageType" to JsonPrimitive(handler.handlerType.messageType.name),
            "annotation" to JsonPrimitive(handler.handlerType.annotationName),
            "returnType" to JsonPrimitive(psiMethod?.returnType?.toQualifiedName() ?: ""),
        )

        psiMethod?.lineNumber()?.let { map["line"] = JsonPrimitive(it) }

        when (handler) {
            is EventHandler -> map["processingGroup"] = JsonPrimitive(handler.processingGroup)
            is SagaEventHandler -> map["processingGroup"] = JsonPrimitive(handler.processingGroup)
            is EventSourcingHandler -> map["entity"] = JsonPrimitive(handler.entity)
            is DeadlineHandler -> map["deadlineName"] = JsonPrimitive(handler.deadlineName)
        }

        return JsonObject(map)
    }

    private fun creatorToJson(creator: MessageCreator): JsonObject? {
        val parentHandler = creator.parentHandler
        val filePath = creator.element.containingFile?.virtualFile?.path ?: ""

        return if (parentHandler != null) {
            val psiMethod = parentHandler.element as? PsiMethod
            val map = mutableMapOf<String, JsonElement>(
                "file" to JsonPrimitive(filePath),
                "class" to JsonPrimitive(psiMethod?.containingClassFqn() ?: ""),
                "method" to JsonPrimitive(psiMethod?.name ?: ""),
                "payload" to JsonPrimitive(creator.payload),
                "source" to JsonPrimitive("handler"),
                "parentHandlerType" to JsonPrimitive(parentHandler.handlerType.name),
                "parentHandlerPayload" to JsonPrimitive(parentHandler.payload),
                "parentHandlerPath" to JsonPrimitive(parentHandler.element.containingFile?.virtualFile?.path),
            )
            psiMethod?.lineNumber()?.let { map["line"] = JsonPrimitive(it) }
            JsonObject(map)
        } else {
            val containingMethod = creator.element.toUElement()?.getContainingUMethod()?.javaPsi
            val map = mutableMapOf<String, JsonElement>(
                "file" to JsonPrimitive(filePath),
                "class" to JsonPrimitive(containingMethod?.containingClassFqn() ?: ""),
                "method" to JsonPrimitive(containingMethod?.name ?: ""),
                "payload" to JsonPrimitive(creator.payload),
                "source" to JsonPrimitive("direct"),
            )
            containingMethod?.lineNumber()?.let { map["line"] = JsonPrimitive(it) }
            JsonObject(map)
        }
    }

    private fun PsiMethod.lineNumber(): Int? {
        val offset = textOffset
        if (offset < 0) return null
        val doc = PsiDocumentManager.getInstance(project).getDocument(containingFile) ?: return null
        if (offset >= doc.textLength) return null
        return doc.getLineNumber(offset) + 1
    }

    private fun writeJsonFile(project: Project, data: JsonObject) {
        val outFile = File(project.basePath, "axon_map.json")
        outFile.writeText(Json.encodeToString(JsonObject.serializer(), data))
    }
}
