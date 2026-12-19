package com.agentickitchen.android.ai

import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.APINotConfiguredException
import com.google.firebase.ai.type.ContentBlockedException
import com.google.firebase.ai.type.FirebaseAIException
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InvalidAPIKeyException
import com.google.firebase.ai.type.PermissionMissingException
import com.google.firebase.ai.type.PromptBlockedException
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ServiceDisabledException
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.GenerationConfig
import com.google.firebase.ai.type.generationConfig
import com.agentickitchen.shared.ai.AiFailureType
import com.agentickitchen.shared.ai.AiProviderId
import com.agentickitchen.shared.ai.AiResult
import com.agentickitchen.shared.ai.CookingChatRequest
import com.agentickitchen.shared.ai.CookingChatResponse
import com.agentickitchen.shared.ai.CookingPhotoRequest
import com.agentickitchen.shared.ai.CookingPhotoResponse
import com.agentickitchen.shared.ai.CookingPlanRequest
import com.agentickitchen.shared.ai.KitchenAiProvider
import com.agentickitchen.shared.ai.KitchenImage
import com.agentickitchen.shared.ai.RecipeOptionsRequest
import com.agentickitchen.shared.ai.RecipeImportNormalizer
import com.agentickitchen.shared.ai.RecipeImportResponse
import com.agentickitchen.shared.ai.RecipeImportSource
import com.agentickitchen.shared.ai.RecipePhotoImportRequest
import com.agentickitchen.shared.ai.RecipeTextImportRequest
import com.agentickitchen.shared.ai.ShoppingImportResponse
import com.agentickitchen.shared.ai.ReceiptExtraction
import com.agentickitchen.shared.ai.ShoppingPhotoRequest
import com.agentickitchen.shared.ai.ShoppingTextRequest
import com.agentickitchen.shared.ai.SubstitutionPlanRequest
import com.agentickitchen.shared.ai.SubstitutionPlanResponse
import com.agentickitchen.shared.ai.dto.CookingPlanResponse
import com.agentickitchen.shared.ai.dto.RecipeOptionsResponse
import com.agentickitchen.shared.ai.prompt.PromptFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.IOException

internal data class FirebaseGatewayResponse(
    val text: String,
    val modelName: String
)

internal fun interface FirebaseModelGateway {
    suspend fun generate(
        kind: FirebaseResponseKind,
        prompt: String,
        image: KitchenImage?
    ): FirebaseGatewayResponse
}

internal fun buildGenerationConfig(kind: FirebaseResponseKind): GenerationConfig =
    generationConfig {
        responseMimeType = "application/json"
        if (kind.schemaMode == FirebaseSchemaMode.STRICT_SCHEMA) {
            responseSchema = kind.schema
        }
    }

internal class FirebaseSdkModelGateway(
    firebaseApp: FirebaseApp,
    private val modelConfig: FirebaseAiModelConfig = FirebaseRemoteModelConfig(firebaseApp)
) : FirebaseModelGateway {
    private val ai = Firebase.ai(
        app = firebaseApp,
        backend = GenerativeBackend.googleAI()
    )

    override suspend fun generate(
        kind: FirebaseResponseKind,
        prompt: String,
        image: KitchenImage?
    ): FirebaseGatewayResponse {
        val modelName = modelConfig.modelFor(kind.task)
        FirebaseAiDiagnostics.logRequest(kind, modelName)
        val model = ai.generativeModel(
            modelName = modelName,
            generationConfig = buildGenerationConfig(kind)
        )
        val response = if (image == null) {
            model.generateContent(prompt)
        } else {
            model.generateContent(
                content {
                    inlineData(image.bytes, image.mimeType)
                    text(prompt)
                }
            )
        }
        return FirebaseGatewayResponse(response.text.orEmpty(), modelName)
    }
}

class FirebaseAiProvider internal constructor(
    private val gateway: FirebaseModelGateway,
    private val requestTimeoutMillis: Long = REMOTE_AI_REQUEST_TIMEOUT_MILLIS
) : KitchenAiProvider {

    constructor(firebaseApp: FirebaseApp) : this(FirebaseSdkModelGateway(firebaseApp))

    override suspend fun generateRecipeOptions(request: RecipeOptionsRequest): AiResult<RecipeOptionsResponse> =
        structured(
            kind = FirebaseResponseKind.RECIPE_OPTIONS,
            prompt = PromptFactory.recipeOptionsPrompt(
                request.ingredients,
                request.equipment,
                request.dietType,
                request.allergies,
                request.language
            ) + PromptFactory.inventoryRecipeOptionsContext(
                inventoryLines = request.inventoryLines,
                strictStock = request.strictStock,
                maxMissingStaples = request.maxMissingStaples,
                servings = request.servings,
                prioritizedIngredients = request.prioritizedIngredients
            ),
            decode = json::decodeFromString,
            validate = { response ->
                response.options.size == 3 &&
                    response.options.map { it.id }.toSet().size == 3 &&
                    response.options.all { option ->
                        option.id.isNotBlank() && option.name.isNotBlank() &&
                            option.summary.isNotBlank() && option.estimatedMinutes > 0 &&
                            option.proposedIngredients.isNotEmpty() &&
                            option.proposedIngredients.all { ingredient ->
                                ingredient.name.isNotBlank() && ingredient.quantity.isFinite() &&
                                    ingredient.quantity > 0.0 && ingredient.unit.isNotBlank()
                            }
                    }
            }
        )

    override suspend fun generateCookingPlan(request: CookingPlanRequest): AiResult<CookingPlanResponse> =
        structured(
            kind = FirebaseResponseKind.COOKING_PLAN,
            prompt = PromptFactory.cookingPlanPrompt(
                request.recipeName,
                request.ingredients,
                request.equipment,
                request.servings,
                request.stoveType,
                request.stoveMaxLevel,
                request.ovenAvailable,
                request.ovenHasFan,
                request.airfryerAvailable,
                request.dietType,
                request.allergies,
                request.language
            ) + PromptFactory.selectedRecipeBillContext(request.selectedRecipeIngredients) + inventoryPlanContext(request) + PromptFactory.importedRecipeContext(request.sourceRecipeIngredientLines, request.sourceRecipeInstructions),
            decode = json::decodeFromString,
            validate = { plan ->
                plan.recipeName.isNotBlank() && plan.servings > 0 &&
                    plan.ingredients.isNotEmpty() && plan.ingredients.all {
                        it.name.isNotBlank() && it.quantity.isFinite() && it.quantity > 0 && it.unit.isNotBlank()
                    } &&
                    plan.steps.isNotEmpty() && plan.steps.all {
                        it.id.isNotBlank() && it.instruction.isNotBlank() &&
                            it.resource.isNotBlank() && it.durationSeconds > 0
                    }
            }
        )

    override suspend fun generateSubstitution(request: SubstitutionPlanRequest): AiResult<SubstitutionPlanResponse> =
        structured(
            kind = FirebaseResponseKind.SUBSTITUTION_PLAN,
            prompt = PromptFactory.substitutionPlanPrompt(request),
            decode = json::decodeFromString,
            validate = { response ->
                response.originalIngredientName.isNotBlank() &&
                    response.replacementIngredient.name.isNotBlank() &&
                    response.replacementIngredient.quantity.isFinite() &&
                    response.replacementIngredient.quantity > 0.0 &&
                    response.reason.isNotBlank() &&
                    response.confidence.isFinite() && response.confidence in 0.0..1.0 &&
                    response.mutatedPlan.ingredients.isNotEmpty() && response.mutatedPlan.steps.isNotEmpty()
            }
        )

    override suspend fun parseShoppingText(request: ShoppingTextRequest): AiResult<ShoppingImportResponse> =
        structured(
            kind = FirebaseResponseKind.SHOPPING_IMPORT,
            prompt = """Parse this shopping text into only explicitly stated food items.
Language: ${request.language}
Text: ${request.text}
Never invent a quantity. Use null when quantity is not stated.
Return only valid JSON for the app's shopping import schema.""",
            decode = json::decodeFromString,
            validate = { validShoppingResponse(it, allowEmpty = false) }
        )

    override suspend fun scanShoppingPhoto(request: ShoppingPhotoRequest): AiResult<ShoppingImportResponse> =
        if (request.isReceipt) {
            structured(
                kind = FirebaseResponseKind.RECEIPT,
                prompt = ReceiptExtraction.prompt(request.language),
                image = request.image,
                decode = ReceiptExtraction::decode,
                validate = { validShoppingResponse(it, allowEmpty = true) }
            )
        } else {
            structured(
                kind = FirebaseResponseKind.SHOPPING_IMPORT,
                prompt = """Inspect this shopping or kitchen photo.
Language: ${request.language}
Return only food items visibly supported by the image.
Never invent hidden items or quantities. Mark uncertainty conservatively.
Return only valid JSON for the app's shopping import schema.""",
                image = request.image,
                decode = json::decodeFromString,
                validate = { validShoppingResponse(it, allowEmpty = true) }
            )
        }

    override suspend fun parseRecipeText(request: RecipeTextImportRequest): AiResult<RecipeImportResponse> =
        RecipeImportNormalizer.normalizeResult(
            structured(
                kind = FirebaseResponseKind.RECIPE_IMPORT_TEXT,
                prompt = PromptFactory.recipeImportTextPrompt(request.text, request.language),
                decode = json::decodeFromString,
                validate = { it.recipe.name.isNotBlank() && it.recipe.ingredients.isNotEmpty() && it.recipe.instructions.isNotEmpty() }
            ),
            source = RecipeImportSource.AI_TEXT,
            sourceLabel = request.sourceLabel,
            sourceUrl = request.sourceUrl
        )

    override suspend fun scanRecipePhoto(request: RecipePhotoImportRequest): AiResult<RecipeImportResponse> =
        RecipeImportNormalizer.normalizeResult(
            structured(
                kind = FirebaseResponseKind.RECIPE_IMPORT_PHOTO,
                prompt = PromptFactory.recipeImportPhotoPrompt(request.language),
                image = request.image,
                decode = json::decodeFromString,
                validate = { it.recipe.name.isNotBlank() && it.recipe.ingredients.isNotEmpty() && it.recipe.instructions.isNotEmpty() }
            ),
            source = RecipeImportSource.AI_PHOTO,
            sourceLabel = request.sourceLabel
        )

    override suspend fun inspectCookingPhoto(request: CookingPhotoRequest): AiResult<CookingPhotoResponse> =
        structured(
            kind = FirebaseResponseKind.COOKING_PHOTO,
            prompt = cookingContext(
                request.recipeName,
                request.plan.toString(),
                request.currentStep,
                request.elapsedSeconds,
                request.resource,
                request.recentTurns.joinToString("\n") { "${it.role}: ${it.text}" },
                request.question,
                request.language,
                photo = true
            ),
            image = request.image,
            decode = json::decodeFromString,
            validate = {
                it.assessment.isNotBlank() &&
                    it.visibleObservation.isNotBlank() &&
                    it.immediateAction.isNotBlank() &&
                    it.uncertainty.isNotBlank()
            }
        )

    override suspend fun askCookingAssistant(request: CookingChatRequest): AiResult<CookingChatResponse> =
        structured(
            kind = FirebaseResponseKind.COOKING_CHAT,
            prompt = cookingContext(
                request.recipeName,
                request.plan.toString(),
                request.currentStep,
                request.elapsedSeconds,
                request.resource,
                request.recentTurns.joinToString("\n") { "${it.role}: ${it.text}" },
                request.question,
                request.language,
                photo = false
            ),
            decode = json::decodeFromString,
            validate = { it.answer.isNotBlank() }
        )

    override suspend fun testConnection(): AiResult<Unit> = when (
        val result = invoke(
            FirebaseResponseKind.CONNECTION_TEST,
            """Reply only with valid JSON: {"status":"ok"}"""
        )
    ) {
        is AiResult.Success -> AiResult.Success(Unit, AiProviderId.FIREBASE, result.model)
        is AiResult.Failure -> result
    }

    private suspend fun <T> structured(
        kind: FirebaseResponseKind,
        prompt: String,
        image: KitchenImage? = null,
        decode: (String) -> T,
        validate: (T) -> Boolean
    ): AiResult<T> = when (val result = invoke(kind, prompt, image)) {
        is AiResult.Failure -> {
            FirebaseAiDiagnostics.logOutcome(kind, result)
            result
        }
        is AiResult.Success -> try {
            val decoded = decode(result.value)
            if (validate(decoded)) {
                FirebaseAiDiagnostics.logOutcome(kind, result)
                AiResult.Success(decoded, AiProviderId.FIREBASE, result.model)
            } else {
                val failed = failure(AiFailureType.InvalidResponse, false, "response_validation_failure")
                FirebaseAiDiagnostics.logOutcome(kind, failed)
                failed
            }
        } catch (_: SerializationException) {
            val failed = failure(AiFailureType.InvalidResponse, true, "json_decode_failure")
            FirebaseAiDiagnostics.logOutcome(kind, failed)
            failed
        } catch (_: IllegalArgumentException) {
            val failed = failure(AiFailureType.InvalidResponse, true, "decode_argument_failure")
            FirebaseAiDiagnostics.logOutcome(kind, failed)
            failed
        }
    }

    private suspend fun invoke(
        kind: FirebaseResponseKind,
        prompt: String,
        image: KitchenImage? = null
    ): AiResult<String> {
        if (image != null && image.bytes.size > MAX_INLINE_IMAGE_BYTES) {
            return failure(AiFailureType.InvalidResponse, false, "request_too_large")
        }
        val before = FirebaseAppCheckFailures.checkpoint()
        return try {
            val response = withTimeout(requestTimeoutMillis) {
                gateway.generate(kind, prompt, image)
            }
            response.text.takeIf(String::isNotBlank)?.let {
                AiResult.Success(it, AiProviderId.FIREBASE, response.modelName)
            } ?: failure(AiFailureType.InvalidResponse, true, "empty_response")
        } catch (_: TimeoutCancellationException) {
            failure(AiFailureType.Timeout, true)
        } catch (error: CancellationException) {
            throw error
        } catch (_: QuotaExceededException) {
            failure(AiFailureType.QuotaExceeded, true)
        } catch (_: RequestTimeoutException) {
            failure(AiFailureType.Timeout, true)
        } catch (_: InvalidAPIKeyException) {
            failure(AiFailureType.Unauthorized, false)
        } catch (error: PermissionMissingException) {
            failure(
                AiFailureType.ProviderUnavailable,
                false,
                FirebaseAppCheckFailures.classify(error, before) ?: "firebase_app_check_or_permission"
            )
        } catch (_: APINotConfiguredException) {
            failure(AiFailureType.ProviderUnavailable, false, FirebaseSetupFailure.NOT_CONFIGURED)
        } catch (_: ServiceDisabledException) {
            failure(AiFailureType.ProviderUnavailable, false, FirebaseSetupFailure.DISABLED)
        } catch (_: PromptBlockedException) {
            failure(AiFailureType.SafetyBlocked, false)
        } catch (_: ContentBlockedException) {
            failure(AiFailureType.SafetyBlocked, false)
        } catch (error: ServerException) {
            val rejection = FirebaseAppCheckFailures.classify(error, before)
            failure(AiFailureType.ProviderUnavailable, rejection == null, rejection)
        } catch (_: IOException) {
            failure(AiFailureType.NetworkUnavailable, true)
        } catch (error: FirebaseAIException) {
            val rejection = FirebaseAppCheckFailures.classify(error, before)
            if (rejection != null) failure(AiFailureType.ProviderUnavailable, false, rejection)
            else failure(AiFailureType.Unknown, true, "firebase_ai_exception")
        } catch (_: Exception) {
            failure(AiFailureType.Unknown, true)
        }
    }

    private fun inventoryPlanContext(request: CookingPlanRequest): String =
        if (request.inventoryLines.isEmpty()) ""
        else "\nAvailable pantry quantities:\n${request.inventoryLines.joinToString("\n")}\nDo not exceed these quantities."

    private fun cookingContext(
        recipeName: String,
        plan: String,
        currentStep: String,
        elapsedSeconds: Long,
        resource: String?,
        recentTurns: String,
        question: String,
        language: String,
        photo: Boolean
    ) = """You are a careful home-cooking assistant.
Language: $language
Recipe: $recipeName
Validated plan: $plan
Current step: $currentStep
Elapsed seconds: $elapsedSeconds
Resource: ${resource.orEmpty()}
Recent conversation:
$recentTurns
Question: $question
${if (photo) "Describe only visible evidence and state uncertainty." else "Answer concisely and safely."}
Return only valid JSON matching the app response schema."""

    companion object {
        const val REMOTE_AI_REQUEST_TIMEOUT_MILLIS = 45_000L
        const val MAX_INLINE_IMAGE_BYTES = 14 * 1024 * 1024

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun validShoppingResponse(response: ShoppingImportResponse, allowEmpty: Boolean): Boolean =
            (allowEmpty || response.items.isNotEmpty()) && response.items.all {
                it.displayName.isNotBlank() &&
                    it.confidence.isFinite() && it.confidence in 0.0..1.0 &&
                    (it.quantity?.let { quantity -> quantity.isFinite() && quantity > 0 } != false)
            }

        private fun failure(
            type: AiFailureType,
            retryable: Boolean,
            technical: String? = null
        ) = AiResult.Failure(type, retryable, type.userMessageRes, technical)
    }
}
