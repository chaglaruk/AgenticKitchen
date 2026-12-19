package com.agentickitchen.android.ai

import com.agentickitchen.shared.ai.AiFailureType
import com.agentickitchen.shared.ai.AiProviderId
import com.agentickitchen.shared.ai.AiResult
import com.agentickitchen.shared.ai.CookingPlanRequest
import com.agentickitchen.shared.ai.KitchenImage
import com.agentickitchen.shared.ai.RecipeOptionsRequest
import com.agentickitchen.shared.ai.RecipePhotoImportRequest
import com.agentickitchen.shared.ai.RecipeTextImportRequest
import com.agentickitchen.shared.ai.ShoppingPhotoRequest
import com.agentickitchen.shared.ai.SubstitutionPlanRequest
import com.agentickitchen.shared.ai.dto.CookingPlanResponse
import com.agentickitchen.shared.ai.dto.CookingStepDto
import com.agentickitchen.shared.ai.dto.PlannedIngredientDto
import com.google.firebase.ai.type.APINotConfiguredException
import com.google.firebase.ai.type.ServiceDisabledException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FirebaseAiProviderTest {
    @Test
    fun firebaseSetupErrorsStayNonRetryableAndKeepDistinctCategories() = runBlocking {
        for ((type, category) in listOf(
            APINotConfiguredException::class.java to "API_NOT_CONFIGURED",
            ServiceDisabledException::class.java to "SERVICE_DISABLED"
        )) {
            // SDK exception constructors are internal to Firebase's Kotlin module.
            val exception = type.getDeclaredConstructor(String::class.java, Throwable::class.java)
                .newInstance("sensitive server detail", null)
            val provider = FirebaseAiProvider(FirebaseModelGateway { _, _, _ -> throw exception })
            val image = KitchenImage(byteArrayOf(1), "image/jpeg")
            val result = provider.scanShoppingPhoto(ShoppingPhotoRequest(image, "English", true)) as AiResult.Failure
            assertEquals(false, result.retryable)
            assertTrue(FirebaseSetupFailure.matches(result))
            assertEquals(category, FirebaseAiDiagnostics.categoryFor(result.type, result.technicalMessage))
        }
    }

    @Test
    fun receiptUsesStrictVisionAndDoesNotInterpretPricesAsQuantities() = runBlocking {
        val image = KitchenImage(byteArrayOf(1), "image/jpeg")
        val provider = FirebaseAiProvider(FirebaseModelGateway { kind, prompt, sent ->
            assertEquals(FirebaseResponseKind.RECEIPT, kind)
            assertEquals(FirebaseAiTask.VISION, kind.task)
            assertEquals(FirebaseSchemaMode.STRICT_SCHEMA, kind.schemaMode)
            assertTrue(prompt.contains("grocery receipt"))
            assertEquals(image, sent)
            FirebaseGatewayResponse(
                """{"lines":[{"name":"Milk","isFood":true,"amountText":"£1.99","uncertain":false,"confidence":0.9}]}""",
                "test"
            )
        })
        val result = provider.scanShoppingPhoto(ShoppingPhotoRequest(image, "English", isReceipt = true))
        val candidate = requireNotNull(result.getOrNull()).items.single()
        assertEquals("Milk", candidate.displayName)
        assertEquals(null, candidate.quantity)
    }

    @Test
    fun `recipe options use reasoning schema and preserve managed model attribution`() = runBlocking {
        var responseKind: FirebaseResponseKind? = null
        val provider = FirebaseAiProvider(FirebaseModelGateway { kind, _, _ ->
            responseKind = kind
            FirebaseGatewayResponse(recipeOptionsJson, "reasoning-test-model")
        })

        val result = provider.generateRecipeOptions(
            RecipeOptionsRequest(
                ingredients = listOf("Pirinç", "Soğan"),
                equipment = setOf("pan"),
                dietType = "none",
                allergies = emptySet(),
                language = "Türkçe"
            )
        )

        assertTrue(result is AiResult.Success)
        assertEquals(FirebaseResponseKind.RECIPE_OPTIONS, responseKind)
        assertEquals(FirebaseAiTask.REASONING, responseKind?.task)
        assertEquals(3, result.getOrNull()?.options?.size)
        assertEquals("Pirinç ve Soğan Tavası", result.getOrNull()?.options?.first()?.name)
        val success = result as AiResult.Success<*>
        assertEquals(AiProviderId.FIREBASE, success.provider)
        assertEquals("reasoning-test-model", success.model)
    }

    @Test
    fun `cooking plan uses reasoning response kind`() = runBlocking {
        var responseKind: FirebaseResponseKind? = null
        val provider = FirebaseAiProvider(FirebaseModelGateway { kind, _, _ ->
            responseKind = kind
            FirebaseGatewayResponse(cookingPlanJson, "reasoning-test-model")
        })

        val result = provider.generateCookingPlan(
            CookingPlanRequest(
                recipeName = "Pirinç ve Soğan Tavası",
                ingredients = listOf("Pirinç", "Soğan"),
                equipment = setOf("pan"),
                servings = 2,
                stoveType = "electric",
                stoveMaxLevel = 9,
                ovenAvailable = false,
                ovenHasFan = false,
                airfryerAvailable = false,
                dietType = "none",
                allergies = emptySet(),
                language = "Türkçe"
            )
        )

        assertTrue(result is AiResult.Success)
        assertEquals(FirebaseResponseKind.COOKING_PLAN, responseKind)
        assertEquals(FirebaseAiTask.REASONING, responseKind?.task)
        assertEquals("Pirinç ve Soğan Tavası", result.getOrNull()?.recipeName)
        assertEquals("Pirinç", result.getOrNull()?.ingredients?.first()?.name)
    }

    @Test
    fun `substitution plan uses reasoning response kind`() = runBlocking {
        var responseKind: FirebaseResponseKind? = null
        val provider = FirebaseAiProvider(FirebaseModelGateway { kind, _, _ ->
            responseKind = kind
            FirebaseGatewayResponse(substitutionJson, "reasoning-test-model")
        })
        val plan = CookingPlanResponse(
            "Rice", 2,
            listOf(PlannedIngredientDto("Rice", 160.0, "g", "rice"), PlannedIngredientDto("Onion", 1.0, "piece", "onion")),
            listOf(CookingStepDto("s1", "prep", "Prep", "counter", 60)),
            emptyList()
        )
        val result = provider.generateSubstitution(
            SubstitutionPlanRequest(plan, "Onion", listOf("2 clove Garlic"), setOf("pan"), "electric", 9, false, false, false, "none", emptySet(), "English")
        )
        assertTrue(result is AiResult.Success)
        assertEquals(FirebaseResponseKind.SUBSTITUTION_PLAN, responseKind)
        assertEquals(FirebaseAiTask.REASONING, responseKind?.task)
        assertEquals("Garlic", result.getOrNull()?.replacementIngredient?.name)
    }

    @Test
    fun `shopping photo uses extraction model class and forwards image`() = runBlocking {
        var imageSeen = false
        var responseKind: FirebaseResponseKind? = null
        val provider = FirebaseAiProvider(FirebaseModelGateway { kind, _, image ->
            responseKind = kind
            imageSeen = image?.bytes?.contentEquals(byteArrayOf(1, 2, 3)) == true
            FirebaseGatewayResponse(
                """{"items":[{"displayName":"Domates","quantity":2.0,"unit":"adet","unitDimension":"count","confidence":0.9,"estimated":false}]}""",
                "extraction-test-model"
            )
        })

        val result = provider.scanShoppingPhoto(
            ShoppingPhotoRequest(
                KitchenImage(byteArrayOf(1, 2, 3), "image/jpeg"),
                "Türkçe"
            )
        )

        assertTrue(imageSeen)
        assertEquals(FirebaseResponseKind.SHOPPING_IMPORT, responseKind)
        assertEquals(FirebaseAiTask.EXTRACTION, responseKind?.task)
        assertTrue(result is AiResult.Success)
    }

    @Test
    fun `shopping photo accepts valid no-items response`() = runBlocking {
        val provider = FirebaseAiProvider(FirebaseModelGateway { _, _, _ ->
            FirebaseGatewayResponse("""{"items":[]}""", "extraction-test-model")
        })

        val result = provider.scanShoppingPhoto(
            ShoppingPhotoRequest(KitchenImage(byteArrayOf(1), "image/jpeg"), "English")
        )

        assertTrue(result is AiResult.Success)
        assertTrue(result.getOrNull()?.items?.isEmpty() == true)
    }

    @Test
    fun `recipe text import uses extraction class and normalizes source`() = runBlocking {
        var responseKind: FirebaseResponseKind? = null
        val provider = FirebaseAiProvider(FirebaseModelGateway { kind, _, _ ->
            responseKind = kind
            FirebaseGatewayResponse(recipeImportJson, "extraction-test-model")
        })
        val result = provider.parseRecipeText(RecipeTextImportRequest("ambiguous recipe", "English", "shared"))
        assertEquals(FirebaseResponseKind.RECIPE_IMPORT_TEXT, responseKind)
        assertEquals(FirebaseAiTask.EXTRACTION, responseKind?.task)
        assertTrue(result is AiResult.Success)
        assertEquals(com.agentickitchen.shared.ai.RecipeImportSource.AI_TEXT, result.getOrNull()?.source)
        assertEquals("shared", result.getOrNull()?.recipe?.sourceLabel)
    }

    @Test
    fun `recipe photo import uses vision class and forwards image`() = runBlocking {
        var imageSeen = false
        var responseKind: FirebaseResponseKind? = null
        val provider = FirebaseAiProvider(FirebaseModelGateway { kind, _, image ->
            responseKind = kind
            imageSeen = image?.bytes?.contentEquals(byteArrayOf(4, 5, 6)) == true
            FirebaseGatewayResponse(recipeImportJson.replace("AI_TEXT", "AI_PHOTO"), "vision-test-model")
        })
        val result = provider.scanRecipePhoto(RecipePhotoImportRequest(KitchenImage(byteArrayOf(4, 5, 6), "image/jpeg"), "English"))
        assertTrue(imageSeen)
        assertEquals(FirebaseResponseKind.RECIPE_IMPORT_PHOTO, responseKind)
        assertEquals(FirebaseAiTask.VISION, responseKind?.task)
        assertTrue(result is AiResult.Success)
    }

    @Test
    fun `cooking photo uses vision model class`() {
        assertEquals(FirebaseAiTask.VISION, FirebaseResponseKind.COOKING_PHOTO.task)
    }

    @Test
    fun `managed request timeout maps to retryable timeout failure`() = runBlocking {
        val provider = FirebaseAiProvider(
            gateway = FirebaseModelGateway { _, _, _ ->
                delay(100)
                FirebaseGatewayResponse("""{"status":"ok"}""", "slow-model")
            },
            requestTimeoutMillis = 10
        )

        val result = provider.testConnection()

        assertEquals(AiFailureType.Timeout, result.failureOrNull()?.type)
        assertTrue(result.failureOrNull()?.retryable == true)
    }

    @Test
    fun `caller cancellation remains cancellation instead of timeout`() = runBlocking {
        val provider = FirebaseAiProvider(
            gateway = FirebaseModelGateway { _, _, _ ->
                delay(10_000)
                FirebaseGatewayResponse("""{"status":"ok"}""", "slow-model")
            },
            requestTimeoutMillis = 45_000
        )
        var cancellationObserved = false

        val job = launch {
            try {
                provider.testConnection()
                fail("Expected caller cancellation")
            } catch (_: CancellationException) {
                cancellationObserved = true
                throw CancellationException()
            }
        }
        yield()
        job.cancelAndJoin()

        assertTrue(cancellationObserved)
        assertTrue(job.isCancelled)
    }

    @Test
    fun `malformed JSON maps to invalid response`() = runBlocking {
        val provider = FirebaseAiProvider(FirebaseModelGateway { _, _, _ ->
            FirebaseGatewayResponse("not-json", "test-model")
        })

        val result = provider.generateRecipeOptions(
            RecipeOptionsRequest(emptyList(), emptySet(), "none", emptySet(), "Türkçe")
        )

        assertEquals(AiFailureType.InvalidResponse, result.failureOrNull()?.type)
    }

    @Test
    fun `blank managed response maps to invalid response`() = runBlocking {
        val provider = FirebaseAiProvider(FirebaseModelGateway { _, _, _ ->
            FirebaseGatewayResponse("", "test-model")
        })
        val result = provider.testConnection()
        assertEquals(AiFailureType.InvalidResponse, result.failureOrNull()?.type)
    }

    private companion object {
        @BeforeClass
        @JvmStatic
        fun silenceDiagnosticsLogcat() {
            FirebaseAiDiagnostics.emit = { _, _ -> }
        }
        val recipeOptionsJson = """
            {"options":[
              {"id":"r1","name":"Pirinç ve Soğan Tavası","summary":"Pratik tava yemeği","difficulty":"easy","estimatedMinutes":20,"requiredEquipment":["pan"],"missingIngredients":[],"proposedIngredients":[{"name":"Pirinç","quantity":100.0,"unit":"g"},{"name":"Soğan","quantity":1.0,"unit":"adet"}]},
              {"id":"r2","name":"Sebzeli Pirinç","summary":"Sebzeli sıcak kase","difficulty":"easy","estimatedMinutes":25,"requiredEquipment":["pan"],"missingIngredients":[],"proposedIngredients":[{"name":"Pirinç","quantity":120.0,"unit":"g"},{"name":"Bezelye","quantity":50.0,"unit":"g"}]},
              {"id":"r3","name":"Soğanlı Pirinç","summary":"Sade ve hızlı","difficulty":"easy","estimatedMinutes":18,"requiredEquipment":["pan"],"missingIngredients":[],"proposedIngredients":[{"name":"Pirinç","quantity":90.0,"unit":"g"},{"name":"Soğan","quantity":2.0,"unit":"adet"}]}
            ]}
        """.trimIndent()

        val substitutionJson = """
            {"originalIngredientName":"Onion","replacementIngredient":{"name":"Garlic","quantity":2.0,"unit":"clove","canonicalIngredientId":"garlic"},"reason":"Available aromatic substitute","confidence":0.8,
             "mutatedPlan":{"recipeName":"Rice","servings":2,
             "ingredients":[{"name":"Rice","quantity":160.0,"unit":"g","canonicalIngredientId":"rice"},{"name":"Garlic","quantity":2.0,"unit":"clove","canonicalIngredientId":"garlic"}],
             "steps":[{"id":"s1","type":"prep","instruction":"Prep garlic","resource":"counter","durationSeconds":60,"dependsOn":[],"visionCheckpointRecommended":false}],"safetyNotes":[]}}
        """.trimIndent()

        val recipeImportJson = """
            {"recipe":{"name":"Tomato Rice","servings":2,"ingredients":[{"displayName":"Rice","quantity":200.0,"unit":"g","confidence":0.98},{"displayName":"Tomato","quantity":2.0,"unit":"adet","confidence":0.95}],"instructions":["Cook rice with tomato."]},"confidence":0.95,"source":"AI_TEXT"}
        """.trimIndent()

        val cookingPlanJson = """
            {"recipeName":"Pirinç ve Soğan Tavası","servings":2,
             "ingredients":[{"name":"Pirinç","quantity":100.0,"unit":"g"},{"name":"Soğan","quantity":1.0,"unit":"adet"}],
             "steps":[{"id":"step_1","type":"prep","instruction":"Pirinci yıka ve süz.","resource":"counter","durationSeconds":120,"dependsOn":[],"visionCheckpointRecommended":false}],
             "safetyNotes":[]}
        """.trimIndent()
    }
}
