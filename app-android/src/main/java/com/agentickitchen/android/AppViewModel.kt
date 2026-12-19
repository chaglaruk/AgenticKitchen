package com.agentickitchen.android

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentickitchen.shared.ai.dto.PlannedIngredientDto
import com.agentickitchen.shared.agents.Orchestrator
import com.agentickitchen.shared.agents.PantryIntelAgent
import com.agentickitchen.shared.models.*
import com.agentickitchen.shared.db.RecipeHistory
import com.agentickitchen.shared.db.RecipeHistoryRepository
import com.agentickitchen.shared.inventory.AdjustmentMode
import com.agentickitchen.shared.inventory.AdjustmentReason
import com.agentickitchen.shared.inventory.InventoryAdjustmentRecord
import com.agentickitchen.shared.inventory.InventoryWorkflow
import com.agentickitchen.shared.inventory.ImportedRecipeBill
import com.agentickitchen.shared.inventory.SelectedRecipeBill
import com.agentickitchen.shared.inventory.SelectedRecipeContractValidator
import com.agentickitchen.shared.inventory.PlannedPantryUsage
import com.agentickitchen.shared.inventory.PendingRecipeUsageRecord
import com.agentickitchen.shared.inventory.ShoppingImportMode
import com.agentickitchen.shared.inventory.InventoryUnits
import com.agentickitchen.shared.inventory.PantryInventoryRepository
import com.agentickitchen.shared.inventory.PantryStockItem
import com.agentickitchen.shared.inventory.ActiveCookingSessionRecord
import com.agentickitchen.shared.inventory.LocalIngredientResolver
import com.agentickitchen.shared.inventory.RecipeMatchCandidate
import com.agentickitchen.shared.inventory.RecipeMatchConstraintPolicy
import com.agentickitchen.shared.inventory.RecipeMatcher
import com.agentickitchen.shared.inventory.RecipeMatchTier
import com.agentickitchen.shared.inventory.RecipeImportDraftPolicy
import com.agentickitchen.shared.inventory.RecipeImportPantryPlanner
import com.agentickitchen.shared.inventory.RecipeImportPantrySummary
import com.agentickitchen.shared.inventory.RecipeImportPlanGuard
import com.agentickitchen.shared.inventory.SubstitutionMutationValidator
import com.agentickitchen.shared.inventory.InMemoryShoppingListRepository
import com.agentickitchen.shared.inventory.PantryShortage
import com.agentickitchen.shared.inventory.ShoppingListItem
import com.agentickitchen.shared.inventory.ShoppingListRepository
import com.agentickitchen.shared.inventory.SmartShoppingPlanner
import com.agentickitchen.shared.inventory.KitchenScanImportPlanner
import com.agentickitchen.shared.inventory.LocatedShoppingCandidate
import com.agentickitchen.shared.inventory.PantryLocation
import com.agentickitchen.shared.scheduler.TargetTimeResolver
import com.agentickitchen.android.data.preferences.AppPreferences
import com.agentickitchen.android.ai.AiProviderFactory
import com.agentickitchen.android.ai.FirebaseAppCheckFailures
import com.agentickitchen.android.ai.FirebaseSetupFailure
import com.agentickitchen.android.ai.ProviderFailure
import com.agentickitchen.android.ai.ProviderFailureCategory
import com.agentickitchen.android.ai.RecipeImportUrlLoader
import com.agentickitchen.shared.ai.AiResult
import com.agentickitchen.shared.ai.AiFailureType
import com.agentickitchen.shared.ai.AiProviderId
import com.agentickitchen.shared.ai.DeterministicRecipeImportParser
import com.agentickitchen.shared.ai.ImportedRecipe
import com.agentickitchen.shared.ai.ImportedRecipeIngredient
import com.agentickitchen.shared.ai.RecipeImportNormalizer
import com.agentickitchen.shared.ai.RecipeImportResponse
import com.agentickitchen.shared.ai.RecipeImportSource
import com.agentickitchen.shared.ai.RecipePhotoImportRequest
import com.agentickitchen.shared.ai.RecipeTextImportRequest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import com.agentickitchen.shared.ai.CookingChatRequest
import com.agentickitchen.shared.ai.CookingChatResponse
import com.agentickitchen.shared.ai.CookingChatTurn
import com.agentickitchen.shared.ai.CookingPhotoRequest
import com.agentickitchen.shared.ai.KitchenAiProvider
import com.agentickitchen.shared.ai.KitchenImage
import com.agentickitchen.shared.ai.ReceiptExtraction
import com.agentickitchen.shared.ai.RecipeOptionsRequest
import com.agentickitchen.shared.ai.ShoppingPhotoRequest
import com.agentickitchen.shared.ai.ShoppingTextRequest
import com.agentickitchen.shared.ai.ShoppingCandidate
import com.agentickitchen.shared.ai.SubstitutionPlanRequest
import com.agentickitchen.shared.ai.SubstitutionPlanResponse
import com.agentickitchen.shared.ai.CookingPlanRequest
import com.agentickitchen.shared.ai.dto.CookingPlanResponse
import com.agentickitchen.shared.scheduler.TargetTimeChoice
import com.agentickitchen.shared.recipes.InMemorySavedRecipeRepository
import com.agentickitchen.shared.recipes.SavedRecipe
import com.agentickitchen.shared.recipes.SavedRecipeRepository
import com.agentickitchen.shared.recipes.SavedRecipeSource
import com.agentickitchen.shared.validator.CookingPlanValidator
import com.agentickitchen.shared.validator.ErrorType
import com.agentickitchen.shared.validator.ValidationError
import com.agentickitchen.shared.validator.normalizeCookingPlan
import com.agentickitchen.shared.validator.normalizeCookingPlanWithSequencing
import com.agentickitchen.shared.cooking.CookingSessionController
import com.agentickitchen.shared.cooking.CookingSessionState
import com.agentickitchen.shared.cooking.CookingSessionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

// ── Dil ───────────────────────────────────────────────────────────────────
object L {
    const val Turkish = "Türkçe"
    const val English = "English"

    private val selectedLanguage = mutableStateOf(deviceLanguage())

    val isTr: Boolean get() = selectedLanguage.value == Turkish

    fun normalize(language: String): String = when (language) {
        Turkish, English -> language
        else -> deviceLanguage()
    }

    fun applyLanguage(language: String) {
        selectedLanguage.value = normalize(language)
    }

    private fun deviceLanguage() = if (Locale.getDefault().language == "tr") Turkish else English
    val appTagline get() = if (isTr) "Mutfağında daha rahat pişir" else "Cook with more confidence"
    val addIngredient get() = if (isTr) "Malzeme ekle..." else "Type an ingredient..."
    val clearAll get() = if (isTr) "Temizle" else "Clear"
    val generatePlan get() = if (isTr) "Tarif Alternatifleri Üret" else "Generate Options"
    val thinking get() = if (isTr) "Tariflere bakıyorum…" else "Finding a few good options…"
    val noIngredientError get() = if (isTr) "Lütfen en az bir malzeme ekleyin." else "Please add at least one ingredient."
    val noEquipmentError get() = if (isTr) "Pişirme aracı seçilmedi." else "No cooking equipment selected."
    val ingredients get() = if (isTr) "Malzemeler" else "Ingredients"
    val settings get() = if (isTr) "Ayarlar" else "Settings"
    val home get() = if (isTr) "Ana Sayfa" else "Home"
    val setupTitle get() = if (isTr) "Mutfağını Tanıtalım 🍳" else "Set Up Your Kitchen 🍳"
    val setupSubtitle get() = if (isTr) "Hangi pişirme araçlarına sahipsin?" else "What cooking equipment do you have?"
    val setupServings get() = if (isTr) "Kaç kişilik yemek yapacaksın?" else "How many servings?"
    val setupTime get() = if (isTr) "Yemek genellikle kaçta hazır olsun?" else "When should meals be ready?"
    val setupStart get() = if (isTr) "Başla!" else "Let's Cook!"
    val hardwareProfile get() = if (isTr) "Donanım Profili" else "Hardware Profile"
    val notifications get() = if (isTr) "Bildirimler" else "Notifications"
    val language get() = if (isTr) "Dil" else "Language"
    val version get() = if (isTr) "Versiyon" else "Version"
    val notifSubtitle get() = if (isTr) "Adım başladığında bildir" else "Notify on each step"
    val app get() = if (isTr) "Uygulama" else "Application"
    val save get() = if (isTr) "Kaydet" else "Save"
    val cancel get() = if (isTr) "İptal" else "Cancel"
    val selectLanguage get() = if (isTr) "Dil Seçin" else "Select Language"
    val persons get() = if (isTr) "kişi" else "persons"
    val stoveType get() = if (isTr) "Ocak Tipi" else "Stove Type"
    val electric get() = if (isTr) "⚡ Elektrik" else "⚡ Electric"
    val gas get() = if (isTr) "🔥 Gaz" else "🔥 Gas"
    val dietary = if (isTr) "Diyet Tercihi" else "Dietary Preference"
    val theme = if (isTr) "Uygulama Teması" else "App Theme"
    val editSetup = if (isTr) "Düzenle" else "Edit Setup"
    val categoryBtn = if (isTr) "Kategoriler" else "Categories"
    val scanIngredients = if (isTr) "Kamerayla Tara" else "Scan Ingredients"
    val hasOven = if (isTr) "Fırın Kullanılabilir" else "Oven Available"
    val serving = if (isTr) "Porsiyon" else "Serving"
}

// ── Ekipman & Malzeme ──────────────────────────────────────────────────
data class CookingEquipment(val id: String, val icon: String, val labelTr: String, val labelEn: String, val resource: String) {
    val label get() = if (L.isTr) labelTr else labelEn
}

val ALL_EQUIPMENT = listOf(
    CookingEquipment("oven",      "🫕", "Fırın",        "Oven",          "oven"),
    CookingEquipment("elec",      "⚡", "Elektrik Ocak","Electric Stove","stovetop"),
    CookingEquipment("gas",       "🔥", "Gaz Ocak",     "Gas Stove",     "stovetop"),
    CookingEquipment("grill",     "🪵", "Mangal",        "BBQ Grill",     "grill"),
    CookingEquipment("camping",   "🏕️", "Piknik Tüpü",  "Camping Stove", "camping"),
    CookingEquipment("airfryer",  "💨", "Hava Fritözü",  "Air Fryer",    "airfryer"),
    CookingEquipment("microwave", "🌀", "Mikrodalga",    "Microwave",     "microwave"),
    CookingEquipment("pan",       "🍳", "Tava/Tencere",  "Pan/Pot",       "stovetop")
)

// ── UI States & Models ─────────────────────────────────────────────────
data class RecipeOption(
    val id: String,
    val type: String,
    val name: String,
    val description: String,
    val sourceLabel: String? = null,
    val proposedIngredients: List<com.agentickitchen.shared.ai.dto.PlannedIngredientDto> = emptyList(),
    val shortages: List<String> = emptyList(),
    val matchTier: RecipeMatchTier = RecipeMatchTier.AI_IDEA,
    val pantryCoveragePercent: Int? = null,
    val expiresTodayMatches: Int = 0,
    val useSoonMatches: Int = 0,
    val estimatedMinutes: Int? = null,
    val equipmentFit: Boolean = true,
    val previouslySuccessful: Boolean = false,
    val servings: Int = 2,
    val requestedTargetTime: TargetTimeChoice? = null,
    val canPrepareFromPantry: Boolean = true
)
data class RecipeRequestSelection(val servings: Int, val targetTime: TargetTimeChoice)

sealed interface SubstitutionState {
    data object Idle : SubstitutionState
    data class Loading(val originalIngredientName: String) : SubstitutionState
    data class Review(
        val originalIngredientName: String,
        val response: SubstitutionPlanResponse,
        val remainingShortages: List<String>
    ) : SubstitutionState
    data class Error(val originalIngredientName: String, val message: String) : SubstitutionState
}

sealed class PlanState {
    object Idle : PlanState()
    data class Loading(val stage: PlanStage) : PlanState()
    data class OptionsReady(val options: List<RecipeOption>) : PlanState()
    data class RecipeActive(
        val sessionId: String = "",
        val recipe: RecipeOption,
        val events: List<ScheduleEvent>,
        val servings: Int = 2,
        val resolvedReadyTimeIso: String = "",
        val cookingPlan: CookingPlanResponse? = null,
        val plannedUsage: List<PlannedPantryUsage> = emptyList(),
        val shortages: List<String> = emptyList(),
        val substitutionState: SubstitutionState = SubstitutionState.Idle,
        val agentChatResponse: String? = null,
        val visionScanResponse: String? = null
    ) : PlanState()
    data class Error(
        val message: String,
        val canUseOffline: Boolean = false,
        val stage: PlanStage
    ) : PlanState()
}

enum class PlanStage { RECIPE_OPTIONS, COOKING_PLAN }

sealed interface ShoppingImportState {
    data object Idle : ShoppingImportState
    data object Loading : ShoppingImportState
    data class Review(
        val candidates: List<ShoppingCandidate>,
        val mode: ShoppingImportMode,
        val source: String,
        val conflicts: List<String> = emptyList()
    ) : ShoppingImportState {
        val isReceipt: Boolean get() = source == "receipt"
    }
    data class Error(val message: String, val managedSetupRequired: Boolean = false) : ShoppingImportState
}

sealed interface RecipeImportState {
    data object Idle : RecipeImportState
    data class Loading(val source: String) : RecipeImportState
    data class Review(
        val response: RecipeImportResponse,
        val pantry: RecipeImportPantrySummary
    ) : RecipeImportState
    data class Error(val message: String) : RecipeImportState
}

sealed interface KitchenScanState {
    data object Idle : KitchenScanState
    data class Loading(
        val location: PantryLocation,
        val candidates: List<LocatedShoppingCandidate>,
        val scannedLocations: Set<PantryLocation>
    ) : KitchenScanState
    data class Review(
        val candidates: List<LocatedShoppingCandidate>,
        val scannedLocations: Set<PantryLocation>,
        val conflicts: List<String> = emptyList()
    ) : KitchenScanState
    data class Error(
        val candidates: List<LocatedShoppingCandidate>,
        val scannedLocations: Set<PantryLocation>,
        val message: String
    ) : KitchenScanState
}

data class InventoryRecipeRequest(
    val servings: Int,
    val strictStock: Boolean,
    val maxMissingStaples: Int,
    val prioritizedIngredients: List<String>,
    val targetTime: TargetTimeChoice = TargetTimeChoice.Flexible
)

data class PendingConsumption(
    val sessionId: String,
    val usages: List<PendingRecipeUsageRecord>
)

sealed class UiEvent {
    data class ShowSnackbar(val message: String) : UiEvent()
    data object NavigateKitchen : UiEvent()
    data class DraftIngredientRemoved(
        val ingredient: String,
        val previousIndex: Int,
        val orderBeforeRemoval: List<String>,
        val message: String
    ) : UiEvent()
}

data class HardwareSettings(
    val stoveType: String = "electric", val stovePowerMax: Int = 9,
    val ovenAvailable: Boolean = true, val ovenHasFan: Boolean = true, val ovenHasGrill: Boolean = false,
    val powerLevel: Int = 7,
    val geminiApiKey: String = "",
    val hfApiKey: String = "",
    val aiProvider: String = "FIREBASE"
)

object CookingProviderSelection {
    const val Firebase = "FIREBASE"
    const val Gemini = "GEMINI"
    const val Free = "FREE"

    private val supportedIds = setOf(Firebase, Gemini, Free)

    fun normalize(providerId: String): String = providerId.takeIf { it in supportedIds } ?: Firebase

    fun needsApiKey(settings: HardwareSettings): Boolean = when (normalize(settings.aiProvider)) {
        Gemini -> settings.geminiApiKey.isBlank()
        else -> false
    }

    fun provider(factory: AiProviderFactory, settings: HardwareSettings): KitchenAiProvider? =
        factory.provider(settings.copy(aiProvider = normalize(settings.aiProvider)))
}

enum class AiConnectionStatus {
    NOT_CONFIGURED,
    TESTING,
    CONNECTED,
    INVALID_KEY,
    QUOTA_UNAVAILABLE,
    NETWORK_FAILURE
}

internal fun canStartPreparedCooking(shortages: List<String>): Boolean = shortages.isEmpty()

internal fun aiConnectionStatusFor(result: AiResult<*>): AiConnectionStatus = when (result) {
    is AiResult.Success -> AiConnectionStatus.CONNECTED
    is AiResult.Failure -> when (result.type) {
        AiFailureType.MissingCredential -> AiConnectionStatus.NOT_CONFIGURED
        AiFailureType.ProviderUnavailable -> if (FirebaseSetupFailure.matches(result)) {
            AiConnectionStatus.NOT_CONFIGURED
        } else AiConnectionStatus.NETWORK_FAILURE
        AiFailureType.Unauthorized -> AiConnectionStatus.INVALID_KEY
        AiFailureType.QuotaExceeded, AiFailureType.RateLimited -> AiConnectionStatus.QUOTA_UNAVAILABLE
        else -> AiConnectionStatus.NETWORK_FAILURE
    }
}
data class DietSettings(val dietType: String = "none", val allergies: Set<String> = emptySet())

internal fun activeRecipeState(
    sessionId: String,
    option: RecipeOption,
    events: List<ScheduleEvent>,
    servings: Int,
    readyTimeIso: String,
    plan: CookingPlanResponse,
    plannedUsage: List<PlannedPantryUsage> = emptyList(),
    shortages: List<String> = emptyList()
) = PlanState.RecipeActive(
    sessionId = sessionId,
    recipe = option,
    events = events,
    servings = servings,
    resolvedReadyTimeIso = readyTimeIso,
    cookingPlan = plan,
    plannedUsage = plannedUsage,
    shortages = shortages
)

internal fun appVerificationMessage(isTr: Boolean, debug: Boolean): String = when {
    debug && isTr -> "Uygulama doğrulanamadı. Firebase App Check'te bu kurulumun debug kaydını kontrol et."
    debug -> "App verification failed. Check this installation’s debug registration in Firebase App Check."
    isTr -> "Uygulama doğrulanamadı. Google Play'den yüklediğin uygulamanın güncel olduğundan emin ol."
    else -> "App verification failed. Check that you have the latest version from Google Play."
}

internal fun managedSetupMessage(isTr: Boolean, debug: Boolean, disabled: Boolean): String = when {
    !debug && isTr -> "Yapay zekâ hizmeti henüz kullanıma hazır değil."
    !debug -> "The AI service is not set up for this app yet."
    disabled && isTr -> "Gerekli bir API devre dışı. Firebase AI Logic için etkin API’leri kontrol et."
    disabled -> "A required API is disabled. Check the enabled APIs for Firebase AI Logic."
    isTr -> "Firebase AI Logic’te Gemini Developer API kurulumunu kontrol et."
    else -> "Check the Gemini Developer API setup in Firebase AI Logic."
}

internal fun readerSafeAiError(error: Throwable?): String {
    if (error is AiRequestException) {
        if (FirebaseSetupFailure.matches(error.failure)) {
            return managedSetupMessage(L.isTr, BuildConfig.DEBUG, error.failure.technicalMessage == FirebaseSetupFailure.DISABLED)
        }
        if (BuildConfig.DEBUG && error.failure.technicalMessage == FirebaseAppCheckFailures.CONCURRENT_REJECTION) {
            return if (L.isTr) "İstek tamamlanamadı. Aynı sırada Firebase App Check doğrulaması da reddedildi. Bu kurulumun debug kaydını kontrol et."
            else "The request failed. Firebase App Check also rejected a verification attempt. Check this installation’s debug registration."
        }
        if (error.failure.technicalMessage == FirebaseAppCheckFailures.REJECTED) {
            return appVerificationMessage(L.isTr, BuildConfig.DEBUG)
        }
        if (error.failure.technicalMessage == "request_too_large") {
            return if (L.isTr) "Fotoğraf gönderilemeyecek kadar büyük. Daha küçük bir fotoğraf seç." else "The photo is too large to send. Choose a smaller photo."
        }
        return when (error.failure.type) {
            AiFailureType.MissingCredential ->
                if (L.isTr) "Gemini anahtarı eksik. Ayarlar bölümünden ekleyebilirsin." else "The Gemini key is missing. Add it in Settings."
            AiFailureType.Unauthorized ->
                if (L.isTr) "Gemini anahtarı geçerli değil. Ayarlar bölümünden kontrol et." else "The Gemini key is not valid. Check it in Settings."
            AiFailureType.QuotaExceeded, AiFailureType.RateLimited ->
                if (L.isTr) "Gemini kullanım sınırına ulaştı. Daha sonra tekrar dene veya çevrimdışı modu seç." else "Gemini has reached its usage limit. Try later or choose Offline mode."
            AiFailureType.NetworkUnavailable, AiFailureType.Timeout ->
                if (L.isTr) "Gemini'ye bağlanılamadı. Bağlantını kontrol et veya çevrimdışı modu seç." else "Could not reach Gemini. Check your connection or choose Offline mode."
            AiFailureType.SafetyBlocked ->
                if (L.isTr) "Gemini bu isteğe yanıt veremedi." else "Gemini could not answer this request."
            AiFailureType.ProviderUnavailable ->
                if (L.isTr) "Sağlayıcı şu anda kullanılamıyor. Daha sonra tekrar dene veya çevrimdışı modu seç." else "The AI provider is unavailable. Try later or choose Offline mode."
            else ->
                if (L.isTr) "Gemini yanıtı kullanılamadı. Tekrar dene veya çevrimdışı modu seç." else "The Gemini response could not be used. Retry or choose Offline mode."
        }
    }
    if (error is ProviderFailure) {
        return when {
            error.statusCode == 429 || error.statusCode == 402 ->
                if (L.isTr) "Sağlayıcı şu anda yoğun veya kullanım sınırına ulaşıldı. Biraz sonra tekrar dene." else "The provider is busy or has reached its usage limit. Try again shortly."
            error.category == ProviderFailureCategory.TIMEOUT || error.category == ProviderFailureCategory.NETWORK ->
                if (L.isTr) "İnternet bağlantısı kurulamadı. Bağlantını kontrol edip tekrar dene." else "Could not connect. Check your internet connection and try again."
            error.providerId == "INVENTORY" ->
                if (L.isTr) "Pişirme planı seçtiğin tarifin malzeme ve stok planıyla uyuşmadı." else "The cooking plan did not match the selected recipe's ingredient and pantry plan."
            error.providerId == "RECIPE_IMPORT" && error.category == ProviderFailureCategory.CONSTRAINT_CONFLICT ->
                if (L.isTr) "Pişirme planı içe aktardığın tarifin malzeme, miktar veya porsiyon bilgileriyle uyuşmadı." else "The cooking plan did not match the imported recipe's ingredients, quantities, or servings."
            error.category == ProviderFailureCategory.CONSTRAINT_CONFLICT ->
                if (L.isTr) "Seçili malzemeler diyet, alerji veya güvenli pişirme koşullarıyla uyuşmuyor." else "The selected ingredients conflict with the diet, allergy, or safe cooking setup."
            else ->
                if (L.isTr) "Şu anda yanıt alınamadı. Tekrar deneyebilirsin." else "No response was available just now. You can try again."
        }
    }
    val message = error?.message.orEmpty().lowercase()
    return when {
        "api_key_missing" in message || "credential" in message || "api key" in message -> if (L.isTr) "Seçili sağlayıcının anahtarı eksik. Ayarlar bölümünden ekleyebilirsin." else "The selected provider is missing its credential. Add it in Settings."
        "quota" in message || "rate" in message || "429" in message -> if (L.isTr) "Sağlayıcı şu anda yoğun veya kullanım sınırına ulaşıldı. Biraz sonra tekrar dene." else "The provider is busy or has reached its usage limit. Try again shortly."
        "timeout" in message || "network" in message || "connect" in message || "internet" in message -> if (L.isTr) "İnternet bağlantısı kurulamadı. Bağlantını kontrol edip tekrar dene." else "Could not connect. Check your internet connection and try again."
        else -> if (L.isTr) "Şu anda yanıt alınamadı. Tekrar deneyebilirsin." else "No response was available just now. You can try again."
    }
}

private class AiRequestException(val failure: AiResult.Failure) : Exception(failure.type.name)

private class PlanValidationException(val validationErrors: List<ValidationError>) :
    Exception(validationErrors.joinToString(",") { it.type.name })

internal fun readerSafePlanValidationError(errors: List<ValidationError>): String {
    val types = errors.map { it.type }.toSet()
    return when {
        ErrorType.DIET_CONFLICT in types || ErrorType.ALLERGEN_CONFLICT in types ->
            if (L.isTr) "Bu tarif diyet veya alerji tercihlerinle uyuşmuyor. Başka bir tarif seç." else "This recipe conflicts with your diet or allergy preferences. Choose another recipe."
        ErrorType.UNAVAILABLE_EQUIPMENT in types || ErrorType.UNKNOWN_RESOURCE in types || ErrorType.POWER_EXCEEDS_MAXIMUM in types ->
            if (L.isTr) "Bu tarif mutfak kurulumundaki araçlarla güvenle hazırlanamaz. Başka bir tarif seç." else "This recipe cannot be prepared safely with your kitchen setup. Choose another recipe."
        ErrorType.UNKNOWN_UNIT in types || ErrorType.MISSING_QUANTITY in types || ErrorType.SERVING_MISMATCH in types ->
            if (L.isTr) "Tarifteki miktarlar anlaşılamadı. Yeniden deneyebilirsin." else "Some recipe quantities could not be understood. Try again."
        else -> if (L.isTr) "Tarif adımları güvenli bir plana dönüştürülemedi. Yeniden deneyebilirsin." else "The recipe steps could not be turned into a safe plan. Try again."
    }
}

internal fun savedRecipeIdFromOptionId(optionId: String): String? = optionId
    .takeIf { it.startsWith("saved:") }
    ?.removePrefix("saved:")
    ?.takeIf(String::isNotBlank)

internal fun preparedRecipeForSaving(active: PlanState.RecipeActive): ImportedRecipe? {
    val plan = active.cookingPlan ?: return null
    val ingredients = plan.ingredients.map {
        ImportedRecipeIngredient(
            displayName = it.name,
            quantity = it.quantity,
            unit = it.unit,
            canonicalIngredientId = it.canonicalIngredientId,
            rawText = "${it.quantity} ${it.unit} ${it.name}",
            confidence = 1.0
        )
    }
    val instructions = plan.steps.map { it.instruction.trim() }.filter(String::isNotEmpty)
    if (ingredients.isEmpty() || instructions.isEmpty()) return null
    return ImportedRecipe(
        name = active.recipe.name,
        servings = active.servings.takeIf { it > 0 } ?: plan.servings,
        ingredients = ingredients,
        instructions = instructions,
        sourceLabel = active.recipe.sourceLabel
    )
}

internal fun savedRecipeSourceFor(active: PlanState.RecipeActive): SavedRecipeSource = when {
    active.recipe.type.equals("imported", ignoreCase = true) -> SavedRecipeSource.IMPORTED
    active.recipe.sourceLabel == AiProviderId.FREE.label -> SavedRecipeSource.GENERATED_OFFLINE
    else -> SavedRecipeSource.GENERATED_AI
}

internal fun stableSavedRecipeId(recipe: ImportedRecipe): String {
    val fingerprint = buildString {
        append(recipe.name.trim().lowercase(Locale.ROOT))
        append('|').append(recipe.servings ?: 0)
        recipe.ingredients.forEach {
            append('|').append(it.displayName.trim().lowercase(Locale.ROOT))
            append(':').append(it.quantity ?: 0.0)
            append(':').append(it.unit.orEmpty().trim().lowercase(Locale.ROOT))
            append(':').append(it.canonicalIngredientId.orEmpty())
        }
        recipe.instructions.forEach { append('|').append(it.trim().lowercase(Locale.ROOT)) }
    }
    return UUID.nameUUIDFromBytes(fingerprint.toByteArray(StandardCharsets.UTF_8)).toString()
}

// ── ViewModel ─────────────────────────────────────────────────────────────
class AppViewModel(
    private val prefs: AppPreferences,
    private val historyRepo: RecipeHistoryRepository,
    private val inventoryRepository: PantryInventoryRepository,
    private val orchestrator: Orchestrator,
    private val pantryIntelAgent: PantryIntelAgent,
    private val providerFactory: AiProviderFactory,
    private val targetTimeResolver: TargetTimeResolver,
    private val shoppingListRepository: ShoppingListRepository = InMemoryShoppingListRepository(),
    private val savedRecipeRepository: SavedRecipeRepository = InMemorySavedRecipeRepository()
) : ViewModel() {

    private val _setupDone = MutableStateFlow(prefs.setupDone())
    val setupDone: StateFlow<Boolean> = _setupDone.asStateFlow()

    private val _isEditingSetup = MutableStateFlow(false)
    val isEditingSetup: StateFlow<Boolean> = _isEditingSetup.asStateFlow()

    private val _selectedEquipment = MutableStateFlow<Set<String>>(loadEquipment())
    val selectedEquipment: StateFlow<Set<String>> = _selectedEquipment.asStateFlow()

    private val _chips = MutableStateFlow(loadIngredientDraft())
    val chips: StateFlow<List<String>> = _chips.asStateFlow()
    private var draftOrder = _chips.value

    private val _inventory = MutableStateFlow(inventoryRepository.getAll())
    val inventory: StateFlow<List<PantryStockItem>> = _inventory.asStateFlow()
    private val _inventoryAdjustments = MutableStateFlow(
        _inventory.value.associate { it.id to inventoryRepository.adjustments(it.id) }
    )
    val inventoryAdjustments = _inventoryAdjustments.asStateFlow()
    private var shoppingImportJob: Job? = null
    private val _shoppingImportState = MutableStateFlow<ShoppingImportState>(ShoppingImportState.Idle)
    val shoppingImportState: StateFlow<ShoppingImportState> = _shoppingImportState.asStateFlow()
    private val _recipeImportState = MutableStateFlow<RecipeImportState>(RecipeImportState.Idle)
    val recipeImportState: StateFlow<RecipeImportState> = _recipeImportState.asStateFlow()
    private var recipeImportJob: Job? = null
    private val _shoppingList = MutableStateFlow(shoppingListRepository.getAll())
    val shoppingList: StateFlow<List<ShoppingListItem>> = _shoppingList.asStateFlow()
    private val _kitchenScanState = MutableStateFlow<KitchenScanState>(KitchenScanState.Idle)
    val kitchenScanState: StateFlow<KitchenScanState> = _kitchenScanState.asStateFlow()
    private var kitchenScanCandidates: List<LocatedShoppingCandidate> = emptyList()
    private var kitchenScanLocations: Set<PantryLocation> = emptySet()
    private val _allPendingConsumptions = MutableStateFlow(
        inventoryRepository.allPendingUsage()
            .groupBy(PendingRecipeUsageRecord::sessionId)
            .map { (sessionId, usages) -> PendingConsumption(sessionId, usages) }
    )
    val allPendingConsumptions: StateFlow<List<PendingConsumption>> = _allPendingConsumptions.asStateFlow()
    private val _pendingConsumption = MutableStateFlow(_allPendingConsumptions.value.firstOrNull())
    val pendingConsumption: StateFlow<PendingConsumption?> = _pendingConsumption.asStateFlow()
    private var inventoryRecipeRequest: InventoryRecipeRequest? = null

    private val _planState = MutableStateFlow<PlanState>(PlanState.Idle)
    val planState: StateFlow<PlanState> = _planState.asStateFlow()
    private val cookingController = CookingSessionController()
    private val _cookingState = MutableStateFlow(CookingSessionState())
    val cookingState: StateFlow<CookingSessionState> = _cookingState.asStateFlow()
    private var cookingTicker: Job? = null

    private val _uiEvent = MutableSharedFlow<UiEvent>(extraBufferCapacity = 16)
    val uiEvent: SharedFlow<UiEvent> = _uiEvent.asSharedFlow()

    private fun emitUiEvent(message: String) {
        viewModelScope.launch { _uiEvent.emit(UiEvent.ShowSnackbar(message)) }
    }

    private val _scannedIngredients = MutableStateFlow<List<String>?>(null)
    val scannedIngredients: StateFlow<List<String>?> = _scannedIngredients.asStateFlow()

    private val _aiError = MutableStateFlow<String?>(null)
    val aiError: StateFlow<String?> = _aiError.asStateFlow()
    fun clearAiError() { _aiError.value = null }
    private val _aiConnectionStatus = MutableStateFlow(AiConnectionStatus.NOT_CONFIGURED)
    val aiConnectionStatus: StateFlow<AiConnectionStatus> = _aiConnectionStatus.asStateFlow()
    private val recentCookingTurns = ArrayDeque<CookingChatTurn>()

    private val _hw = MutableStateFlow(loadHardwareSettings())
    val hardwareSettings: StateFlow<HardwareSettings> = _hw.asStateFlow()
    val dietSettings = MutableStateFlow(prefs.dietSettings())
    val theme = MutableStateFlow(prefs.theme())
    val language = MutableStateFlow(L.normalize(prefs.language()))
    private var lastOptions: List<RecipeOption> = emptyList()
    private val _pantryIntel = MutableStateFlow(
        pantryIntelAgent.analyze(
            ingredients = _chips.value,
            equipment = _selectedEquipment.value,
            dietType = dietSettings.value.dietType
        )
    )
    val pantryIntel: StateFlow<PantryIntelReport> = _pantryIntel.asStateFlow()

    private val _history = MutableStateFlow<List<RecipeHistory>>(emptyList())
    val history: StateFlow<List<RecipeHistory>> = _history.asStateFlow()
    private val _savedRecipes = MutableStateFlow(savedRecipeRepository.getAll())
    val savedRecipes: StateFlow<List<SavedRecipe>> = _savedRecipes.asStateFlow()
    private var pendingSavedRecipePreparation: Pair<String, SavedRecipe>? = null

    init {
        L.applyLanguage(language.value)
        loadHistory()
        restoreActiveSession()
    }
    
    private fun loadHistory() {
        _history.value = historyRepo.getAllHistory()
    }

    private fun refreshSavedRecipes() {
        _savedRecipes.value = savedRecipeRepository.getAll()
    }

    fun savePreparedRecipe() {
        val active = _planState.value as? PlanState.RecipeActive ?: run {
            emitUiEvent(if (L.isTr) "Önce bir tarif hazırla." else "Prepare a recipe first.")
            return
        }
        val recipe = preparedRecipeForSaving(active) ?: run {
            emitUiEvent(if (L.isTr) "Bu tarif henüz kaydedilecek kadar tamamlanmadı." else "This recipe is not complete enough to save yet.")
            return
        }
        val linkedId = savedRecipeIdFromOptionId(active.recipe.id)
        val id = linkedId ?: stableSavedRecipeId(recipe)
        val existing = savedRecipeRepository.getById(id)
        val now = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        savedRecipeRepository.upsert(
            SavedRecipe(
                id = id,
                recipe = recipe,
                source = existing?.source ?: savedRecipeSourceFor(active),
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
                lastCookedAt = existing?.lastCookedAt,
                cookCount = existing?.cookCount ?: 0
            )
        )
        refreshSavedRecipes()
        emitUiEvent(if (L.isTr) "Tarif Tariflerim'e kaydedildi." else "Recipe saved to My Recipes.")
    }

    fun deleteSavedRecipe(id: String) {
        val existing = savedRecipeRepository.getById(id) ?: return
        savedRecipeRepository.delete(id)
        refreshSavedRecipes()
        emitUiEvent(
            if (L.isTr) "${existing.recipe.name} silindi." else "${existing.recipe.name} deleted."
        )
    }

    fun cookSavedRecipe(id: String) {
        val saved = savedRecipeRepository.getById(id) ?: run {
            refreshSavedRecipes()
            emitUiEvent(if (L.isTr) "Kaydedilen tarif bulunamadı." else "The saved recipe could not be found.")
            return
        }
        pendingSavedRecipePreparation = id to saved
        prepareImportedRecipe(saved.recipe)
    }

    private fun restoreActiveSession() {
        refreshPendingConsumptions()
        val activeSessions = inventoryRepository.getAllActiveSessions()
        val sessionRecord = activeSessions.firstOrNull() ?: return
        try {
            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val plan = json.decodeFromString<CookingPlanResponse>(sessionRecord.cookingPlanJson)
            val events = json.decodeFromString<List<ScheduleEvent>>(sessionRecord.eventsJson)
            val plannedUsage = json.decodeFromString<List<PlannedPantryUsage>>(sessionRecord.plannedUsageJson)
            val completedStepIds = json.decodeFromString<Set<String>>(sessionRecord.completedStepIdsJson)
            val skippedStepIds = json.decodeFromString<Set<String>>(sessionRecord.skippedStepIdsJson)
            val chatTurns = json.decodeFromString<List<CookingChatTurn>>(sessionRecord.recentChatTurnsJson)

            recentCookingTurns.clear()
            chatTurns.forEach { recentCookingTurns.addLast(it) }

            val option = RecipeOption(
                id = sessionRecord.recipeOptionId,
                type = sessionRecord.recipeType,
                name = sessionRecord.recipeName,
                description = sessionRecord.description,
                sourceLabel = sessionRecord.sourceLabel,
                proposedIngredients = plan.ingredients
            )

            val restoredState = activeRecipeState(
                sessionId = sessionRecord.sessionId,
                option = option,
                events = events,
                servings = sessionRecord.servings,
                readyTimeIso = sessionRecord.resolvedReadyTimeIso,
                plan = plan,
                plannedUsage = plannedUsage,
                shortages = InventoryWorkflow.planUsage(plan, _inventory.value, reservedQuantities()).shortages
            )
            _planState.value = restoredState

            val restoredStatus = try {
                CookingSessionStatus.valueOf(sessionRecord.status)
            } catch (_: Exception) {
                CookingSessionStatus.READY
            }

            _cookingState.value = cookingController.restore(
                recipe = sessionRecord.recipeName,
                schedule = events,
                status = restoredStatus,
                startedAtMillis = sessionRecord.startedAtMillis,
                accumulatedElapsedSeconds = sessionRecord.accumulatedElapsedSeconds,
                lastRunningStartMillis = sessionRecord.lastRunningStartMillis,
                pausedAtMillis = sessionRecord.pausedAtMillis,
                completed = completedStepIds,
                skipped = skippedStepIds
            )

            if (_cookingState.value.status == CookingSessionStatus.RUNNING) {
                startCookingTicker()
            } else if (restoredStatus == CookingSessionStatus.RUNNING) {
                // Repair pre-fix RUNNING records that become terminal after wall-clock reconciliation.
                persistActiveSession()
                exposePendingConsumption()
            }
        } catch (e: Exception) {
            AppLogger.w("Recovery", "Failed to restore active session: ${e.message}")
        }
    }

    private fun persistActiveSession() {
        val activeState = _planState.value as? PlanState.RecipeActive ?: return
        val currentCooking = _cookingState.value
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val nowIso = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

        val record = ActiveCookingSessionRecord(
            sessionId = activeState.sessionId,
            recipeOptionId = activeState.recipe.id,
            recipeName = activeState.recipe.name,
            recipeType = activeState.recipe.type,
            description = activeState.recipe.description,
            sourceLabel = activeState.recipe.sourceLabel,
            servings = activeState.servings,
            resolvedReadyTimeIso = activeState.resolvedReadyTimeIso,
            cookingPlanJson = activeState.cookingPlan?.let { json.encodeToString(it) }.orEmpty(),
            eventsJson = json.encodeToString(activeState.events),
            plannedUsageJson = json.encodeToString(activeState.plannedUsage),
            status = currentCooking.status.name,
            startedAtMillis = System.currentTimeMillis() - (currentCooking.elapsedSeconds * 1000L),
            accumulatedElapsedSeconds = currentCooking.elapsedSeconds,
            lastRunningStartMillis = if (currentCooking.status == CookingSessionStatus.RUNNING) System.currentTimeMillis() else null,
            pausedAtMillis = if (currentCooking.status == CookingSessionStatus.PAUSED) System.currentTimeMillis() else null,
            completedStepIdsJson = json.encodeToString(currentCooking.completed),
            skippedStepIdsJson = json.encodeToString(currentCooking.skipped),
            recentChatTurnsJson = json.encodeToString(recentCookingTurns.toList()),
            updatedAtIso = nowIso
        )
        inventoryRepository.saveActiveSession(record)
    }

    internal fun refreshPendingConsumptions() {
        val groups = inventoryRepository.allPendingUsage()
            .groupBy(PendingRecipeUsageRecord::sessionId)
            .map { (sessionId, usages) -> PendingConsumption(sessionId, usages) }
        _allPendingConsumptions.value = groups
        _pendingConsumption.value = groups.firstOrNull()
    }

    fun completeSetup(equipment: Set<String>, hw: HardwareSettings) {
        AppLogger.i("Setup", "Kurulum tamamlandı")
        _selectedEquipment.value = equipment
        _hw.value = hw
        _setupDone.value = true
        _isEditingSetup.value = false
        prefs.saveSetup(true, equipment)
        saveHardwareSettings(hw)
        refreshPantryIntel()
    }

    fun startEditingSetup() { _isEditingSetup.value = true }
    fun cancelEditingSetup() { _isEditingSetup.value = false }
    fun addChip(name: String) {
        val canonical = canonicalIngredientName(name, L.isTr)
        if (canonical.isNotEmpty() && !_chips.value.any { it.equals(canonical, ignoreCase = true) }) {
            draftOrder = draftOrder.filterNot { it.equals(canonical, ignoreCase = true) } + canonical
            saveIngredientDraft(_chips.value + canonical)
        }
    }
    fun addMultipleChips(names: List<String>) {
        val updated = _chips.value.toMutableList()
        names.map { canonicalIngredientName(it, L.isTr) }.filter(String::isNotEmpty).forEach { ingredient ->
            if (updated.none { it.equals(ingredient, ignoreCase = true) }) updated += ingredient
        }
        if (updated != _chips.value) {
            updated.filterNot { candidate ->
                _chips.value.any { it.equals(candidate, ignoreCase = true) }
            }.forEach { addition ->
                draftOrder = draftOrder.filterNot { it.equals(addition, ignoreCase = true) } + addition
            }
            saveIngredientDraft(updated)
        }
    }
    fun removeChip(name: String) {
        val before = _chips.value
        val index = before.indexOf(name)
        if (index < 0) return
        saveIngredientDraft(before.toMutableList().apply { removeAt(index) })
        _uiEvent.tryEmit(
            UiEvent.DraftIngredientRemoved(
                ingredient = name,
                previousIndex = index,
                orderBeforeRemoval = draftOrder,
                message = if (L.isTr) "$name kaldırıldı" else "$name removed"
            )
        )
    }

    fun restoreRemovedChip(event: UiEvent.DraftIngredientRemoved) {
        if (_chips.value.any { it.equals(event.ingredient, ignoreCase = true) }) return
        val restored = _chips.value.toMutableList()
        val previous = event.orderBeforeRemoval.take(event.previousIndex).asReversed()
            .firstOrNull { candidate -> restored.any { it.equals(candidate, ignoreCase = true) } }
        val next = event.orderBeforeRemoval.drop(event.previousIndex + 1)
            .firstOrNull { candidate -> restored.any { it.equals(candidate, ignoreCase = true) } }
        val insertionIndex = when {
            previous != null -> restored.indexOfFirst { it.equals(previous, ignoreCase = true) } + 1
            next != null -> restored.indexOfFirst { it.equals(next, ignoreCase = true) }
            else -> event.previousIndex.coerceIn(0, restored.size)
        }
        restored.add(insertionIndex, event.ingredient)
        saveIngredientDraft(restored)
    }
    fun clearAll() {
        draftOrder = emptyList()
        saveIngredientDraft(emptyList())
        _planState.value = PlanState.Idle
        lastOptions = emptyList()
    }

    private fun loadIngredientDraft(): List<String> = buildList {
        prefs.ingredientDraft().map(String::trim).filter(String::isNotEmpty).forEach { ingredient ->
            if (none { it.equals(ingredient, ignoreCase = true) }) add(ingredient)
        }
    }

    private fun saveIngredientDraft(ingredients: List<String>) {
        _chips.value = ingredients
        prefs.saveIngredientDraft(ingredients)
        refreshPantryIntel()
    }

    fun saveInventoryItem(
        existing: PantryStockItem?,
        name: String,
        quantity: Double,
        unit: String,
        packageLabel: String?
    ) {
        val cleanName = name.trim()
        val normalized = runCatching { InventoryUnits.normalize(quantity, unit) }.getOrElse {
            emitUiEvent(if (L.isTr) "Geçerli bir stok miktarı gir." else "Enter a valid pantry amount.")
            return
        }
        if (cleanName.isEmpty()) {
            emitUiEvent(if (L.isTr) "Malzeme adı gerekli." else "Ingredient name is required.")
            return
        }
        val now = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val item = PantryStockItem(
            id = existing?.id ?: UUID.randomUUID().toString(),
            canonicalIngredientId = existing?.canonicalIngredientId,
            originalName = cleanName,
            displayNameTr = existing?.displayNameTr,
            displayNameEn = existing?.displayNameEn,
            quantity = normalized.quantity,
            unit = normalized.unit,
            unitDimension = normalized.dimension,
            packageLabel = packageLabel?.trim()?.takeIf(String::isNotEmpty),
            isEstimated = existing?.isEstimated ?: false,
            confidence = existing?.confidence,
            source = existing?.source ?: "manual",
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )
        inventoryRepository.upsert(
            item,
            InventoryAdjustmentRecord(
                id = UUID.randomUUID().toString(),
                itemId = item.id,
                amount = item.quantity,
                mode = if (existing == null) AdjustmentMode.DELTA else AdjustmentMode.REPLACE,
                reason = if (existing == null) AdjustmentReason.MANUAL_ADD else AdjustmentReason.RECOUNT,
                source = "manual",
                timestamp = now
            )
        )
        refreshInventory()
    }

    fun deleteInventoryItem(item: PantryStockItem) {
        val now = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        inventoryRepository.delete(
            item,
            InventoryAdjustmentRecord(
                id = UUID.randomUUID().toString(),
                itemId = item.id,
                amount = item.quantity,
                mode = AdjustmentMode.REPLACE,
                reason = AdjustmentReason.DELETION,
                source = "manual",
                timestamp = now
            )
        )
        refreshInventory()
    }

    internal fun refreshInventory() {
        _inventory.value = inventoryRepository.getAll()
        _inventoryAdjustments.value = _inventory.value.associate { item ->
            item.id to inventoryRepository.adjustments(item.id)
        }
    }

    private fun reservedQuantities(): Map<String, Double> =
        inventoryRepository.allPendingUsage()
            .filter { it.status == "reserved" }
            .groupBy(PendingRecipeUsageRecord::itemId)
            .mapValues { (_, usages) ->
                usages.sumOf { InventoryUnits.normalize(it.plannedQuantity, it.unit).quantity }
            }

    private fun shoppingImportError(error: Throwable): ShoppingImportState.Error {
        val setupRequired = error is AiRequestException && FirebaseSetupFailure.matches(error.failure)
        val message = readerSafeCurrentProviderError(error)
        val hint = when {
            !setupRequired -> ""
            L.isTr -> " Ürünleri kilere elle ekleyebilirsin."
            else -> " You can add items to the pantry manually."
        }
        return ShoppingImportState.Error(message + hint, managedSetupRequired = setupRequired)
    }

    fun importShoppingText(text: String, mode: ShoppingImportMode) {
        if (text.isBlank() || _shoppingImportState.value == ShoppingImportState.Loading) return
        parseShoppingTextLocally(text, L.isTr)?.let { candidates ->
            _shoppingImportState.value = ShoppingImportState.Review(candidates, mode, "local_text")
            return
        }
        shoppingImportJob = viewModelScope.launch {
            _shoppingImportState.value = ShoppingImportState.Loading
            try {
                val response = executeAiWithProvider {
                    it.parseShoppingText(ShoppingTextRequest(text.trim(), language.value)).requireValue()
                }
                ensureActive()
                _shoppingImportState.value = ShoppingImportState.Review(response.items, mode, "text")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                _shoppingImportState.value = shoppingImportError(error)
            }
        }
    }

    fun importShoppingPhoto(image: Bitmap, mode: ShoppingImportMode, isReceipt: Boolean) {
        startShoppingPhoto(mode, isReceipt) {
            withContext(Dispatchers.Default) { encodeKitchenImage(image) }
        }
    }

    internal fun startShoppingPhoto(mode: ShoppingImportMode, isReceipt: Boolean, encode: suspend () -> KitchenImage) {
        if (_shoppingImportState.value == ShoppingImportState.Loading) return
        _shoppingImportState.value = ShoppingImportState.Loading
        shoppingImportJob = viewModelScope.launch {
            try {
                val response = executeAiWithProvider {
                    it.scanShoppingPhoto(ShoppingPhotoRequest(encode(), language.value, isReceipt)).requireValue()
                }
                ensureActive()
                _shoppingImportState.value = when {
                    isReceipt && response.items.isEmpty() -> ShoppingImportState.Error(
                        if (L.isTr) "Fişte gıda ürünü okunamadı. Daha net bir fotoğraf dene."
                        else "No groceries could be read. Try a clearer receipt photo."
                    )
                    isReceipt -> ShoppingImportState.Review(response.items, ShoppingImportMode.ADD, "receipt")
                    else -> ShoppingImportState.Review(response.items, mode, "photo")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                _shoppingImportState.value = shoppingImportError(error)
            }
        }
    }

    fun confirmShoppingImport(candidates: List<ShoppingCandidate>, mode: ShoppingImportMode): Boolean {
        val review = _shoppingImportState.value as? ShoppingImportState.Review ?: return false
        if (candidates.isEmpty()) return false
        val checked = if (review.isReceipt) {
            if (mode != ShoppingImportMode.ADD) return false
            candidates.map { ReceiptExtraction.reviewed(it) ?: return false }
        } else candidates
        val timestamp = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val plan = InventoryWorkflow.planImport(
            existing = inventoryRepository.getAll(),
            candidates = checked,
            mode = mode,
            timestamp = timestamp,
            idFactory = { UUID.randomUUID().toString() }
        )
        if (plan.conflicts.isNotEmpty()) {
            _shoppingImportState.value = review.copy(conflicts = plan.conflicts)
            return false
        }
        inventoryRepository.applyMutations(plan.mutations)
        refreshInventory()
        _shoppingImportState.value = ShoppingImportState.Idle
        emitUiEvent(if (L.isTr) "Mutfak stoğu güncellendi." else "Kitchen inventory updated.")
        return true
    }

    fun clearShoppingImport() {
        shoppingImportJob?.cancel()
        shoppingImportJob = null
        _shoppingImportState.value = ShoppingImportState.Idle
    }


    fun importRecipeText(text: String) {
        importRecipeTextInternal(text, sourceOverride = null)
    }

    fun importSharedRecipe(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val singleUrl = clean.takeIf { it.matches(Regex("(?is)^https?://\\S+$")) }
        if (singleUrl != null) {
            importRecipeUrlInternal(singleUrl, RecipeImportSource.ANDROID_SHARE)
        } else {
            importRecipeTextInternal(clean, RecipeImportSource.ANDROID_SHARE)
        }
    }

    private fun importRecipeTextInternal(text: String, sourceOverride: RecipeImportSource?) {
        val clean = text.trim()
        if (clean.isBlank()) return
        if (clean.length > RecipeImportUrlLoader.MAX_AI_TEXT_CHARS) {
            _recipeImportState.value = RecipeImportState.Error(
                if (L.isTr) "Tarif metni çok uzun. Daha kısa bir tarif metni kullan." else "The recipe text is too long. Use a shorter recipe text."
            )
            return
        }
        recipeImportJob?.cancel()
        val deterministic = DeterministicRecipeImportParser.parsePlainText(clean, sourceLabel = if (L.isTr) "Yapıştırılan tarif" else "Pasted recipe")
        if (deterministic != null) {
            presentRecipeImport(deterministic, sourceOverride)
            return
        }
        recipeImportJob = viewModelScope.launch {
            _recipeImportState.value = RecipeImportState.Loading("text")
            try {
                val response = executeAiWithProvider { provider ->
                    provider.parseRecipeText(
                        RecipeTextImportRequest(
                            text = clean,
                            language = language.value,
                            sourceLabel = if (L.isTr) "Yapıştırılan tarif" else "Pasted recipe"
                        )
                    ).requireValue()
                }
                presentRecipeImport(response, sourceOverride)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _recipeImportState.value = RecipeImportState.Error(recipeImportError(error))
            }
        }
    }

    fun importRecipeUrl(url: String) {
        importRecipeUrlInternal(url, sourceOverride = null)
    }

    private fun importRecipeUrlInternal(url: String, sourceOverride: RecipeImportSource?) {
        val clean = url.trim()
        if (clean.isBlank()) return
        recipeImportJob?.cancel()
        recipeImportJob = viewModelScope.launch {
            _recipeImportState.value = RecipeImportState.Loading("url")
            try {
                val loaded = RecipeImportUrlLoader().use { loader ->
                    loader.load(clean).getOrElse { throw it }
                }
                val deterministic = DeterministicRecipeImportParser.parseJsonLd(
                    loaded.body,
                    sourceLabel = loaded.sourceLabel,
                    sourceUrl = loaded.finalUrl
                )
                val response = deterministic ?: executeAiWithProvider { provider ->
                    val visibleText = RecipeImportUrlLoader.visibleRecipeText(loaded.body)
                    if (visibleText.isBlank()) throw IllegalArgumentException("No visible recipe text")
                    provider.parseRecipeText(
                        RecipeTextImportRequest(
                            text = visibleText,
                            language = language.value,
                            sourceLabel = loaded.sourceLabel,
                            sourceUrl = loaded.finalUrl
                        )
                    ).requireValue()
                }
                presentRecipeImport(response, sourceOverride)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _recipeImportState.value = RecipeImportState.Error(recipeImportError(error))
            }
        }
    }

    fun importRecipePhoto(image: Bitmap) {
        recipeImportJob?.cancel()
        recipeImportJob = viewModelScope.launch {
            _recipeImportState.value = RecipeImportState.Loading("photo")
            try {
                val response = executeAiWithProvider { provider ->
                    provider.scanRecipePhoto(
                        RecipePhotoImportRequest(
                            image = encodeKitchenImage(image),
                            language = language.value,
                            sourceLabel = if (L.isTr) "Tarif fotoğrafı" else "Recipe photo"
                        )
                    ).requireValue()
                }
                presentRecipeImport(response, null)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _recipeImportState.value = RecipeImportState.Error(recipeImportError(error))
            }
        }
    }

    private fun presentRecipeImport(response: RecipeImportResponse, sourceOverride: RecipeImportSource?): Boolean {
        val source = sourceOverride ?: response.source
        val normalized = RecipeImportNormalizer.normalize(
            response = response,
            source = source,
            sourceLabel = response.recipe.sourceLabel,
            sourceUrl = response.recipe.sourceUrl
        ) ?: run {
            _recipeImportState.value = RecipeImportState.Error(
                if (L.isTr) "Tarif güvenilir biçimde okunamadı." else "The recipe could not be read reliably."
            )
            return false
        }
        val pantry = RecipeImportPantryPlanner.compare(normalized.recipe, _inventory.value, reservedQuantities())
        _recipeImportState.value = RecipeImportState.Review(normalized, pantry)
        return true
    }

    fun clearRecipeImport() {
        recipeImportJob?.cancel()
        recipeImportJob = null
        _recipeImportState.value = RecipeImportState.Idle
    }

    private fun recipeImportError(error: Throwable): String {
        if (error is AiRequestException && error.failure.technicalMessage == "recipe_import_not_supported") {
            return if (L.isTr) {
                "Seçili çevrimdışı sağlayıcı tarif içe aktaramıyor. Firebase veya Gemini seç."
            } else {
                "The selected offline provider cannot import recipes. Choose Firebase or Gemini."
            }
        }
        val message = error.message.orEmpty()
        if (message.contains("Blocked recipe URL host", ignoreCase = true) ||
            message.contains("Only HTTP(S)", ignoreCase = true) ||
            message.contains("Recipe URL credentials", ignoreCase = true)) {
            return if (L.isTr) "Bu tarif bağlantısı güvenlik nedeniyle açılamadı." else "This recipe link was blocked for safety."
        }
        if (message.contains("too large", ignoreCase = true)) {
            return if (L.isTr) "Tarif sayfası çok büyük." else "The recipe page is too large."
        }
        return readerSafeCurrentProviderError(error)
    }

    fun prepareImportedRecipe(recipe: ImportedRecipe) {
        val savedContext = pendingSavedRecipePreparation?.takeIf { it.second.recipe == recipe }
        pendingSavedRecipePreparation = null
        if (!canReplacePreparedRecipe(_cookingState.value.status)) {
            emitUiEvent(
                if (L.isTr) "Devam eden pişirmeyi bitirmeden başka bir tarif hazırlayamazsın."
                else "Finish the active cooking session before preparing another recipe."
            )
            return
        }
        val issues = RecipeImportDraftPolicy.issues(recipe)
        if (issues.isNotEmpty()) {
            emitUiEvent(
                if (L.isTr) "Tarif adı, porsiyon, miktarlar, birimler ve adımlar tamamlanmalı."
                else "Recipe name, servings, amounts, units, and steps must be complete."
            )
            return
        }
        val normalizedResponse = if (savedContext != null) {
            RecipeImportNormalizer.normalize(
                response = RecipeImportResponse(
                    recipe = recipe,
                    confidence = 1.0,
                    uncertainty = null,
                    source = RecipeImportSource.PLAIN_TEXT
                ),
                source = RecipeImportSource.PLAIN_TEXT,
                sourceLabel = recipe.sourceLabel,
                sourceUrl = recipe.sourceUrl
            ) ?: return
        } else {
            val sourceReview = _recipeImportState.value as? RecipeImportState.Review ?: return
            RecipeImportNormalizer.normalize(
                response = sourceReview.response.copy(recipe = recipe),
                source = sourceReview.response.source,
                sourceLabel = recipe.sourceLabel,
                sourceUrl = recipe.sourceUrl
            ) ?: return
        }
        val imported = normalizedResponse.recipe
        val importedPantry = RecipeImportPantryPlanner.compare(imported, _inventory.value, reservedQuantities())
        if (!importedPantry.readyForValidatedPlan && savedContext == null) {
            _recipeImportState.value = RecipeImportState.Review(normalizedResponse, importedPantry)
            emitUiEvent(if (L.isTr) "Önce belirsiz tarif miktarlarını düzelt." else "Resolve the uncertain recipe amounts first.")
            return
        }
        val authoritativeImportedBill = ImportedRecipeBill.fromReviewed(imported)

        viewModelScope.launch {
            if (savedContext == null) {
                _recipeImportState.value = RecipeImportState.Loading("prepare")
            }
            _planState.value = PlanState.Loading(PlanStage.COOKING_PLAN)
            try {
                executeAiWithProvider { provider ->
                    val hw = _hw.value
                    val servings = imported.servings ?: throw IllegalArgumentException("Missing servings")
                    val normalizedImported = normalizeCookingPlanWithSequencing(
                        provider.generateCookingPlan(
                            buildImportedCookingPlanRequest(
                                recipe = imported,
                                authoritativeBill = authoritativeImportedBill,
                                equipment = _selectedEquipment.value,
                                stoveType = selectedStoveType(),
                                stoveMaxLevel = hw.stovePowerMax,
                                ovenAvailable = hw.ovenAvailable,
                                ovenHasFan = hw.ovenHasFan,
                                airfryerAvailable = "airfryer" in _selectedEquipment.value,
                                dietType = dietSettings.value.dietType,
                                allergies = dietSettings.value.allergies,
                                language = language.value,
                                inventoryLines = _inventory.value.map { "${it.quantity} ${it.unit} ${it.originalName}" }
                            )
                        ).requireValue()
                    )
                    val plan = normalizedImported.plan
                    PlanNormalizationDiagnostics.log(normalizedImported.sequencing)
                    val billContract = SelectedRecipeContractValidator.validate(
                        expectedBill = authoritativeImportedBill,
                        planIngredients = plan.ingredients
                    )
                    RecipeImportDiagnostics.logBillContract(
                        billContract,
                        expectedCount = authoritativeImportedBill.size,
                        planCount = plan.ingredients.size
                    )
                    if (!billContract.valid) {
                        throw ProviderFailure("RECIPE_IMPORT", ProviderFailureCategory.CONSTRAINT_CONFLICT)
                    }
                    val sourceGuard = RecipeImportPlanGuard.validate(imported, plan)
                    RecipeImportDiagnostics.logSourceGuard(sourceGuard)
                    if (!sourceGuard.valid) {
                        throw ProviderFailure("RECIPE_IMPORT", ProviderFailureCategory.CONSTRAINT_CONFLICT)
                    }
                    val validation = CookingPlanValidator(
                        _selectedEquipment.value,
                        hw.stovePowerMax,
                        selectedStoveType(),
                        hw.ovenAvailable,
                        _selectedEquipment.value.contains("airfryer"),
                        dietSettings.value.dietType,
                        dietSettings.value.allergies,
                        servings
                    ).validate(plan)
                    PlanValidationDiagnostics.logValidation(validation)
                    if (!validation.valid) throw PlanValidationException(validation.errors)

                    val usagePlan = InventoryWorkflow.planUsage(plan, _inventory.value, reservedQuantities())
                    val sessionId = UUID.randomUUID().toString()
                    val sequentialSeconds = plan.steps.sumOf { it.durationSeconds.toLong() }.coerceAtLeast(60L)
                    val readyTimeIso = ZonedDateTime.now().plusSeconds(sequentialSeconds)
                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                    val option = RecipeOption(
                        id = savedContext?.let { "saved:${it.first}" } ?: "import-$sessionId",
                        type = "imported",
                        name = imported.name,
                        description = if (savedContext != null) {
                            if (L.isTr) "Kaydedilen tarif" else "Saved recipe"
                        } else {
                            if (L.isTr) "İçe aktarılan tarif" else "Imported recipe"
                        },
                        sourceLabel = imported.sourceLabel ?: when (normalizedResponse.source) {
                            RecipeImportSource.URL_JSON_LD -> if (L.isTr) "Web tarifi" else "Web recipe"
                            RecipeImportSource.PLAIN_TEXT -> if (L.isTr) "Metin tarifi" else "Text recipe"
                            RecipeImportSource.AI_TEXT -> if (L.isTr) "AI ile çıkarılan tarif" else "AI-extracted recipe"
                            RecipeImportSource.AI_PHOTO -> if (L.isTr) "Fotoğraftan tarif" else "Recipe from photo"
                            RecipeImportSource.ANDROID_SHARE -> if (L.isTr) "Paylaşılan tarif" else "Shared recipe"
                        },
                        proposedIngredients = plan.ingredients,
                        shortages = usagePlan.shortages,
                        matchTier = when (usagePlan.shortages.size) {
                            0 -> RecipeMatchTier.READY_NOW
                            1 -> RecipeMatchTier.MISSING_ONE
                            else -> RecipeMatchTier.MISSING_TWO
                        },
                        pantryCoveragePercent = if (imported.ingredients.isEmpty()) 0 else
                            ((importedPantry.availableCount * 100.0) / imported.ingredients.size).toInt(),
                        servings = servings,
                        canPrepareFromPantry = usagePlan.shortages.isEmpty()
                    )
                    val session = RecipeSession(
                        sessionId,
                        readyTimeIso,
                        plan.ingredients.map { IngredientAmount(slugify(it.name), quantityToGrams(it.quantity, it.unit)) },
                        "kitchen",
                        plan.steps.map { RecipeStep(it.id, it.type, it.resource, it.targetTemperatureC, it.durationSeconds, it.instruction, it.dependsOn) }
                    )
                    val schedule = orchestrator.startSession(session)
                    historyRepo.insertRecipe(
                        sessionId,
                        imported.name,
                        plan.ingredients.joinToString { "${it.quantity} ${it.unit} ${it.name}" },
                        ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                        "started"
                    )
                    loadHistory()
                    inventoryRecipeRequest = null
                    lastOptions = emptyList()
                    cookingTicker?.cancel()
                    recentCookingTurns.clear()
                    _cookingState.value = preparedCookingState(imported.name)
                    _planState.value = activeRecipeState(
                        sessionId,
                        option,
                        schedule.events,
                        servings,
                        readyTimeIso,
                        plan,
                        usagePlan.usages,
                        usagePlan.shortages
                    )
                    if (savedContext == null) {
                        _recipeImportState.value = RecipeImportState.Idle
                    }
                    persistActiveSession()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val message = when (error) {
                    is PlanValidationException -> readerSafePlanValidationError(error.validationErrors)
                    else -> recipeImportError(error)
                }
                if (savedContext == null) {
                    _recipeImportState.value = RecipeImportState.Review(normalizedResponse, importedPantry)
                }
                _planState.value = PlanState.Error(message, canUseOffline = false, stage = PlanStage.COOKING_PLAN)
                emitUiEvent(message)
            }
        }
    }

    fun reuseHistoryIngredients(names: List<String>) {
        val localized = names.map { canonicalIngredientName(it, L.isTr) }
            .filter(String::isNotBlank)
            .distinctBy { it.lowercase(Locale.ROOT) }
        if (localized.isNotEmpty()) {
            draftOrder = localized
            saveIngredientDraft(localized)
        }
    }

    fun startSession() {
        inventoryRecipeRequest = null
        requestRecipeOptions(_chips.value, null)
    }

    fun startInventorySession(request: InventoryRecipeRequest) {
        if (_inventory.value.isEmpty()) {
            _planState.value = PlanState.Error(if (L.isTr) "Önce mutfak stoğuna ürün ekle." else "Add items to your kitchen inventory first.", stage = PlanStage.RECIPE_OPTIONS)
            return
        }
        inventoryRecipeRequest = request
        requestRecipeOptions(_inventory.value.map(PantryStockItem::originalName), request)
    }

    private fun requestedReadyMinutes(choice: TargetTimeChoice): Int? {
        if (choice == TargetTimeChoice.Flexible) return null
        val now = ZonedDateTime.now()
        val target = targetTimeResolver.resolve(choice, now.toInstant()).getOrNull() ?: return null
        return java.time.Duration.between(now, target)
            .toMinutes()
            .coerceIn(0L, Int.MAX_VALUE.toLong())
            .toInt()
    }

    private fun requestRecipeOptions(
        ingredients: List<String>,
        inventoryRequest: InventoryRecipeRequest?
    ) {
        if (ingredients.isEmpty()) { _planState.value = PlanState.Error(L.noIngredientError, stage = PlanStage.RECIPE_OPTIONS); return }
        AppLogger.i("Session", "Recipe option request started")
        viewModelScope.launch {
            _planState.value = PlanState.Loading(PlanStage.RECIPE_OPTIONS)
            try {
                executeAiWithProvider { provider ->
                    val result = provider.generateRecipeOptions(
                        RecipeOptionsRequest(
                            ingredients = ingredients,
                            equipment = _selectedEquipment.value,
                            dietType = dietSettings.value.dietType,
                            allergies = dietSettings.value.allergies,
                            language = language.value,
                            inventoryLines = if (inventoryRequest == null) emptyList() else _inventory.value.map {
                                "${it.quantity} ${it.unit} ${it.originalName}"
                            },
                            strictStock = inventoryRequest?.strictStock == true,
                            maxMissingStaples = inventoryRequest?.maxMissingStaples ?: 0,
                            prioritizedIngredients = inventoryRequest?.prioritizedIngredients.orEmpty(),
                            servings = inventoryRequest?.servings ?: 2
                        )
                    )
                    val response = result.requireValue()
                    val sourceLabel = (result as? AiResult.Success)?.provider
                        ?.takeIf { it == com.agentickitchen.shared.ai.AiProviderId.FREE }
                        ?.label
                    if (inventoryRequest == null) {
                        lastOptions = response.options.map { dto ->
                            RecipeOption(
                                id = dto.id,
                                type = dto.difficulty,
                                name = dto.name,
                                description = dto.summary,
                                sourceLabel = sourceLabel,
                                proposedIngredients = dto.proposedIngredients,
                                shortages = emptyList(),
                                matchTier = RecipeMatchTier.AI_IDEA,
                                pantryCoveragePercent = null,
                                estimatedMinutes = dto.estimatedMinutes,
                                equipmentFit = dto.requiredEquipment.all(_selectedEquipment.value::contains)
                            )
                        }
                    } else {
                        val successfulRecipeNames = _history.value
                            .filter { it.status.equals("completed", ignoreCase = true) }
                            .map { it.name }
                        val ranked = RecipeMatcher.rank(
                            candidates = response.options.map { dto ->
                                RecipeMatchCandidate(
                                    id = dto.id,
                                    proposedIngredients = dto.proposedIngredients,
                                    requiredEquipment = dto.requiredEquipment.toSet(),
                                    estimatedMinutes = dto.estimatedMinutes,
                                    safetyAllowed = RecipeMatchConstraintPolicy.safetyAllowed(
                                        dto.proposedIngredients,
                                        dietSettings.value.allergies
                                    ),
                                    dietAllowed = RecipeMatchConstraintPolicy.dietAllowed(
                                        dto.proposedIngredients,
                                        dietSettings.value.dietType
                                    ),
                                    previouslySuccessful = successfulRecipeNames.any { it.equals(dto.name, ignoreCase = true) }
                                )
                            },
                            inventory = _inventory.value,
                            reservedByItem = reservedQuantities(),
                            availableEquipment = _selectedEquipment.value,
                            prioritizedIngredients = inventoryRequest.prioritizedIngredients,
                            requestedReadyMinutes = requestedReadyMinutes(inventoryRequest.targetTime)
                        )
                        val optionById = response.options.associateBy { it.id }
                        RecipeMatchDiagnostics.logMatches(
                            ranked,
                            response.options.associate { it.id to it.proposedIngredients.size }
                        )
                        val allowed = ranked.filter { match ->
                            RecipeMatcher.shouldSurface(
                                result = match,
                                strictStock = inventoryRequest.strictStock,
                                maxMissingStaples = inventoryRequest.maxMissingStaples
                            )
                        }
                        if (allowed.isEmpty()) {
                            throw AiRequestException(
                                AiResult.Failure(
                                    AiFailureType.InvalidPlan,
                                    true,
                                    AiFailureType.InvalidPlan.userMessageRes
                                )
                            )
                        }
                        lastOptions = allowed.mapNotNull { match ->
                            optionById[match.candidateId]?.let { dto ->
                                RecipeOption(
                                    id = dto.id,
                                    type = dto.difficulty,
                                    name = dto.name,
                                    description = dto.summary,
                                    sourceLabel = sourceLabel,
                                    proposedIngredients = dto.proposedIngredients,
                                    shortages = match.shortages,
                                    matchTier = match.tier,
                                    pantryCoveragePercent = match.pantryCoveragePercent,
                                    expiresTodayMatches = match.expiresTodayMatches,
                                    useSoonMatches = match.useSoonMatches,
                                    estimatedMinutes = dto.estimatedMinutes,
                                    equipmentFit = match.equipmentFit,
                                    previouslySuccessful = match.previouslySuccessful,
                                    servings = inventoryRequest.servings,
                                    requestedTargetTime = inventoryRequest.targetTime,
                                    canPrepareFromPantry = RecipeMatcher.canPrepareFromPantry(match)
                                )
                            }
                        }
                    }
                    _planState.value = PlanState.OptionsReady(lastOptions)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (e: Exception) {
                logAiFailure("Options", e)
                val errorMsg = readerSafeCurrentProviderError(e)
                emitUiEvent(errorMsg)
                _planState.value = PlanState.Error(
                    errorMsg,
                    canUseOffline = CookingProviderSelection.normalize(_hw.value.aiProvider) == CookingProviderSelection.Gemini,
                    stage = PlanStage.RECIPE_OPTIONS
                )
            }
        }
    }

    fun backToOptions() {
        val currentState = _planState.value
        if (currentState is PlanState.RecipeActive) {
            val status = _cookingState.value.status
            if (status in setOf(CookingSessionStatus.RUNNING, CookingSessionStatus.PAUSED)) {
                emitUiEvent(
                    if (L.isTr) "Devam eden pişirmeyi bitirmeden tariflere dönemezsin."
                    else "Finish the active cooking session before returning to recipes."
                )
                return
            }
            val hasPendingReconciliation = inventoryRepository.pendingUsage(currentState.sessionId)
                .any { it.status == "reserved" }
            if (hasPendingReconciliation) {
                exposePendingConsumption()
                emitUiEvent(
                    if (L.isTr) "Önce stok kullanımını onayla veya iptal et."
                    else "Confirm or cancel pantry usage before returning to recipes."
                )
                return
            }
            inventoryRepository.deleteActiveSession(currentState.sessionId)
            _cookingState.value = CookingSessionState()
            if (currentState.recipe.type == "imported") {
                _planState.value = PlanState.Idle
                viewModelScope.launch { _uiEvent.emit(UiEvent.NavigateKitchen) }
                return
            }
            if (lastOptions.isNotEmpty()) {
                _planState.value = PlanState.OptionsReady(lastOptions)
            } else {
                startSession()
            }
        }
    }

    fun requestPantrySubstitution(originalIngredientName: String) {
        val active = _planState.value as? PlanState.RecipeActive ?: return
        val plan = active.cookingPlan ?: return
        if (_cookingState.value.status != CookingSessionStatus.READY) {
            emitUiEvent(if (L.isTr) "Değişiklik yalnızca pişirme başlamadan önce yapılabilir." else "Substitutions can only be applied before cooking starts.")
            return
        }
        if (active.shortages.none { shortage ->
                LocalIngredientResolver.matches(shortage, null, originalIngredientName, null)
            }) {
            emitUiEvent(if (L.isTr) "Bu malzeme mevcut planın eksiklerinden biri değil." else "That ingredient is not a current plan shortage.")
            return
        }
        val provider = CookingProviderSelection.provider(providerFactory, _hw.value)
        if (provider == null) {
            emitUiEvent(if (L.isTr) "Güvenli değişiklik önerisi şu anda kullanılamıyor." else "A safe substitution suggestion is not available right now.")
            return
        }
        _planState.value = active.copy(substitutionState = SubstitutionState.Loading(originalIngredientName))
        viewModelScope.launch {
            try {
                val hw = _hw.value
                val result = provider.generateSubstitution(
                    SubstitutionPlanRequest(
                        plan = plan,
                        missingIngredientName = originalIngredientName,
                        inventoryLines = _inventory.value.map { "${it.quantity} ${it.unit} ${it.originalName}" },
                        equipment = _selectedEquipment.value,
                        stoveType = hw.stoveType,
                        stoveMaxLevel = hw.stovePowerMax,
                        ovenAvailable = hw.ovenAvailable,
                        ovenHasFan = hw.ovenHasFan,
                        airfryerAvailable = _selectedEquipment.value.contains("airfryer"),
                        dietType = dietSettings.value.dietType,
                        allergies = dietSettings.value.allergies,
                        language = language.value
                    )
                ).requireValue()
                val current = _planState.value as? PlanState.RecipeActive ?: return@launch
                if (current.sessionId != active.sessionId || _cookingState.value.status != CookingSessionStatus.READY) return@launch
                val normalizedMutation = normalizeCookingPlanWithSequencing(result.mutatedPlan)
                PlanNormalizationDiagnostics.log(normalizedMutation.sequencing)
                val normalizedResult = result.copy(mutatedPlan = normalizedMutation.plan)
                val structural = SubstitutionMutationValidator.validate(plan, originalIngredientName, normalizedResult)
                if (!structural.valid) throw ProviderFailure("SUBSTITUTION", ProviderFailureCategory.CONSTRAINT_CONFLICT)
                val validation = CookingPlanValidator(
                    _selectedEquipment.value,
                    hw.stovePowerMax,
                    hw.stoveType,
                    hw.ovenAvailable,
                    _selectedEquipment.value.contains("airfryer"),
                    dietSettings.value.dietType,
                    dietSettings.value.allergies,
                    current.servings
                ).validate(normalizedResult.mutatedPlan)
                PlanValidationDiagnostics.logValidation(validation)
                if (!validation.valid) throw PlanValidationException(validation.errors)
                val usage = InventoryWorkflow.planUsage(normalizedResult.mutatedPlan, _inventory.value, reservedQuantities())
                if (usage.shortages.size >= current.shortages.size || usage.shortages.any {
                        LocalIngredientResolver.matches(it, null, originalIngredientName, null)
                    }) {
                    throw ProviderFailure("SUBSTITUTION", ProviderFailureCategory.CONSTRAINT_CONFLICT)
                }
                _planState.value = current.copy(
                    substitutionState = SubstitutionState.Review(originalIngredientName, normalizedResult, usage.shortages)
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val current = _planState.value as? PlanState.RecipeActive ?: return@launch
                if (current.sessionId != active.sessionId) return@launch
                val message = if (error is AiRequestException && error.failure.technicalMessage == "substitution_not_supported") {
                    if (L.isTr) "Çevrimdışı sağlayıcı bu değişikliği güvenle öneremiyor." else "The offline provider cannot safely propose this substitution."
                } else {
                    readerSafeAiError(error)
                }
                _planState.value = current.copy(
                    substitutionState = SubstitutionState.Error(originalIngredientName, message)
                )
            }
        }
    }

    fun dismissPantrySubstitution() {
        val active = _planState.value as? PlanState.RecipeActive ?: return
        _planState.value = active.copy(substitutionState = SubstitutionState.Idle)
    }

    fun applyPantrySubstitution() {
        val active = _planState.value as? PlanState.RecipeActive ?: return
        val review = active.substitutionState as? SubstitutionState.Review ?: return
        val before = active.cookingPlan ?: return
        if (_cookingState.value.status != CookingSessionStatus.READY) {
            emitUiEvent(if (L.isTr) "Pişirme başladıktan sonra plan değiştirilemez." else "The plan cannot be changed after cooking starts.")
            return
        }
        viewModelScope.launch {
            try {
                val hw = _hw.value
                val structural = SubstitutionMutationValidator.validate(before, review.originalIngredientName, review.response)
                if (!structural.valid) throw ProviderFailure("SUBSTITUTION", ProviderFailureCategory.CONSTRAINT_CONFLICT)
                val normalizedApply = normalizeCookingPlanWithSequencing(review.response.mutatedPlan)
                PlanNormalizationDiagnostics.log(normalizedApply.sequencing)
                val response = review.response.copy(mutatedPlan = normalizedApply.plan)
                val validation = CookingPlanValidator(
                    _selectedEquipment.value,
                    hw.stovePowerMax,
                    hw.stoveType,
                    hw.ovenAvailable,
                    _selectedEquipment.value.contains("airfryer"),
                    dietSettings.value.dietType,
                    dietSettings.value.allergies,
                    active.servings
                ).validate(response.mutatedPlan)
                PlanValidationDiagnostics.logValidation(validation)
                if (!validation.valid) throw PlanValidationException(validation.errors)
                val usage = InventoryWorkflow.planUsage(response.mutatedPlan, _inventory.value, reservedQuantities())
                if (usage.shortages.size >= active.shortages.size || usage.shortages.any {
                        LocalIngredientResolver.matches(it, null, review.originalIngredientName, null)
                    }) {
                    throw ProviderFailure("SUBSTITUTION", ProviderFailureCategory.CONSTRAINT_CONFLICT)
                }
                val session = RecipeSession(
                    active.sessionId,
                    active.resolvedReadyTimeIso,
                    response.mutatedPlan.ingredients.map { IngredientAmount(slugify(it.name), quantityToGrams(it.quantity, it.unit)) },
                    "kitchen",
                    response.mutatedPlan.steps.map {
                        RecipeStep(it.id, it.type, it.resource, it.targetTemperatureC, it.durationSeconds, it.instruction, it.dependsOn)
                    }
                )
                val schedule = orchestrator.startSession(session)
                _planState.value = active.copy(
                    recipe = active.recipe.copy(
                        proposedIngredients = response.mutatedPlan.ingredients,
                        shortages = usage.shortages
                    ),
                    events = schedule.events,
                    cookingPlan = response.mutatedPlan,
                    plannedUsage = usage.usages,
                    shortages = usage.shortages,
                    substitutionState = SubstitutionState.Idle
                )
                persistActiveSession()
                reconcileTrackedShoppingForRecipe(active.recipe.id, active.recipe.name, usage.shortageDetails)
                emitUiEvent(if (L.isTr) "Değişiklik plana uygulandı ve zamanlama yeniden hesaplandı." else "Substitution applied and the schedule was recalculated.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val current = _planState.value as? PlanState.RecipeActive ?: return@launch
                _planState.value = current.copy(
                    substitutionState = SubstitutionState.Error(review.originalIngredientName, readerSafeAiError(error))
                )
            }
        }
    }

    fun addCurrentShortagesToShoppingList() {
        val active = _planState.value as? PlanState.RecipeActive ?: return
        val plan = active.cookingPlan ?: return
        val usage = InventoryWorkflow.planUsage(plan, _inventory.value, reservedQuantities())
        if (usage.shortageDetails.isEmpty()) {
            emitUiEvent(if (L.isTr) "Bu tarif için alınacak eksik malzeme yok." else "There are no missing items to buy for this recipe.")
            return
        }
        replaceRecipeShopping(active.recipe.id, active.recipe.name, usage.shortageDetails)
        emitUiEvent(if (L.isTr) "Eksik malzemeler alışveriş listesine eklendi." else "Missing ingredients were added to your shopping list.")
    }

    fun setShoppingItemChecked(id: String, checked: Boolean) {
        shoppingListRepository.setChecked(id, checked)
        refreshShoppingList()
    }

    fun deleteShoppingItem(id: String) {
        shoppingListRepository.delete(id)
        refreshShoppingList()
    }

    fun clearCheckedShoppingItems() {
        shoppingListRepository.clearChecked()
        refreshShoppingList()
    }

    private fun refreshShoppingList() {
        _shoppingList.value = shoppingListRepository.getAll()
    }

    private fun replaceRecipeShopping(sourceRecipeId: String, sourceRecipeName: String, shortages: List<PantryShortage>) {
        val timestamp = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val items = SmartShoppingPlanner.planForRecipe(
            existing = shoppingListRepository.getAll(),
            shortages = shortages,
            sourceRecipeId = sourceRecipeId,
            sourceRecipeName = sourceRecipeName,
            timestamp = timestamp,
            idFactory = { UUID.randomUUID().toString() }
        )
        shoppingListRepository.replaceRecipeShortages(sourceRecipeId, items)
        refreshShoppingList()
    }

    private fun reconcileTrackedShoppingForRecipe(sourceRecipeId: String, sourceRecipeName: String, shortages: List<PantryShortage>) {
        if (shoppingListRepository.getAll().none { it.sourceRecipeId == sourceRecipeId }) return
        replaceRecipeShopping(sourceRecipeId, sourceRecipeName, shortages)
    }

    fun startCooking() {
        val active = _planState.value as? PlanState.RecipeActive ?: run {
            _cookingState.value = CookingSessionState(
                status = CookingSessionStatus.ERROR,
                error = if (L.isTr) "Önce bir tarif seç." else "Choose a recipe first."
            )
            return
        }
        if (!canStartPreparedCooking(active.shortages)) {
            _cookingState.value = _cookingState.value.copy(
                recipeName = active.recipe.name,
                status = CookingSessionStatus.READY,
                error = if (L.isTr) {
                    "Pişirmeye başlamadan önce eksik malzemeleri tamamla veya güvenli bir alternatif uygula."
                } else {
                    "Resolve missing ingredients or apply a safe substitution before starting cooking."
                }
            )
            return
        }
        if (_cookingState.value.status in setOf(CookingSessionStatus.RUNNING, CookingSessionStatus.PAUSED)) {
            _cookingState.value = _cookingState.value.copy(
                error = if (L.isTr) "Pişirme zaten devam ediyor." else "Cooking is already running."
            )
            return
        }
        val existingReservingSessions = inventoryRepository.allPendingUsage()
            .filter { it.status == "reserved" && it.sessionId != active.sessionId }
        if (existingReservingSessions.isNotEmpty()) {
            _cookingState.value = CookingSessionState(
                recipeName = active.recipe.name,
                status = CookingSessionStatus.ERROR,
                error = if (L.isTr) "Başka bir aktif pişirme seansı tamamlanmayı bekliyor." else "Another active cooking session is pending completion."
            )
            return
        }
        if (active.plannedUsage.isNotEmpty()) {
            val timestamp = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
            val reservations = active.plannedUsage.map {
                PendingRecipeUsageRecord(
                    sessionId = active.sessionId,
                    itemId = it.itemId,
                    plannedQuantity = it.plannedQuantity,
                    unit = it.unit,
                    status = "reserved",
                    timestamp = timestamp
                )
            }
            if (!inventoryRepository.reserve(reservations)) {
                _cookingState.value = CookingSessionState(
                    recipeName = active.recipe.name,
                    status = CookingSessionStatus.ERROR,
                    error = if (L.isTr) {
                        "Bu tarif için yeterli kullanılabilir stok kalmadı."
                    } else {
                        "There is no longer enough available stock for this recipe."
                    }
                )
                return
            }
        }
        _cookingState.value = cookingController.start(active.recipe.name, active.events)
        if (_cookingState.value.status == CookingSessionStatus.RUNNING) {
            savedRecipeIdFromOptionId(active.recipe.id)?.let { savedId ->
                val now = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                savedRecipeRepository.recordCooked(savedId, now)
                refreshSavedRecipes()
            }
        }
        persistActiveSession()
        startCookingTicker()
    }

    fun pauseCooking() {
        _cookingState.value = cookingController.pause()
        cookingTicker?.cancel()
        persistActiveSession()
    }

    fun resumeCooking() {
        _cookingState.value = cookingController.resume()
        persistActiveSession()
        startCookingTicker()
    }

    fun completeCookingStep(id: String) {
        _cookingState.value = cookingController.complete(id)
        persistActiveSession()
        stopTickerIfFinished()
    }

    fun skipCookingStep(id: String) {
        _cookingState.value = cookingController.skip(id)
        persistActiveSession()
        stopTickerIfFinished()
    }

    fun endCooking() {
        _cookingState.value = cookingController.end()
        cookingTicker?.cancel()
        persistActiveSession()
        exposePendingConsumption()
    }

    fun consumePlannedInventory(sessionId: String? = null) {
        val pending = (if (sessionId != null) _allPendingConsumptions.value.firstOrNull { it.sessionId == sessionId } else _pendingConsumption.value) ?: return
        consumeInventory(pending.sessionId, pending.usages.associate { it.itemId to it.plannedQuantity })
    }

    fun consumeActualInventory(actualQuantities: Map<String, Double>, sessionId: String? = null) {
        val pending = (if (sessionId != null) _allPendingConsumptions.value.firstOrNull { it.sessionId == sessionId } else _pendingConsumption.value) ?: return
        consumeInventory(pending.sessionId, actualQuantities)
    }

    fun cancelInventoryConsumption(sessionId: String? = null) {
        val pendingSessionId = sessionId ?: _pendingConsumption.value?.sessionId ?: return
        inventoryRepository.releaseReservation(pendingSessionId)
        inventoryRepository.deleteActiveSession(pendingSessionId)
        val active = _planState.value as? PlanState.RecipeActive
        if (active?.sessionId == pendingSessionId) {
            _planState.value = PlanState.Idle
            _cookingState.value = CookingSessionState()
        }
        refreshInventory()
        refreshPendingConsumptions()
    }

    private fun consumeInventory(sessionId: String, actualQuantities: Map<String, Double>) {
        if (actualQuantities.values.any { !it.isFinite() || it <= 0.0 }) {
            emitUiEvent(if (L.isTr) "Kullanılan miktarlar sıfırdan büyük olmalı." else "Used amounts must be greater than zero.")
            return
        }
        if (!inventoryRepository.consume(sessionId, actualQuantities)) {
            emitUiEvent(if (L.isTr) "Stok miktarları uygulanamadı." else "The pantry amounts could not be applied.")
            return
        }
        // On successful consumption: refresh inventory, reload canonical pending state from repository,
        // remove the consumed session, and expose the next pending session if one exists.
        refreshInventory()
        refreshPendingConsumptions()

        // Clear active recipe/cooking state only if the consumed session was the currently active session
        val active = _planState.value as? PlanState.RecipeActive
        if (active?.sessionId == sessionId) {
            if (_cookingState.value.status == CookingSessionStatus.COMPLETED) {
                historyRepo.updateStatus(sessionId, "completed")
                loadHistory()
            }
            _planState.value = PlanState.Idle
            _cookingState.value = CookingSessionState()
        }
    }

    private fun startCookingTicker() {
        cookingTicker?.cancel()
        if (_cookingState.value.status != CookingSessionStatus.RUNNING) return
        cookingTicker = viewModelScope.launch {
            while (true) {
                _cookingState.value = cookingController.current()
                if (_cookingState.value.status != CookingSessionStatus.RUNNING) {
                    persistActiveSession()
                    exposePendingConsumption()
                    break
                }
                delay(500)
            }
        }
    }

    private fun stopTickerIfFinished() {
        if (_cookingState.value.status != CookingSessionStatus.RUNNING) {
            cookingTicker?.cancel()
            exposePendingConsumption()
        }
    }

    private fun exposePendingConsumption() {
        refreshPendingConsumptions()
    }

    fun refreshSession() {
        inventoryRecipeRequest?.let(::startInventorySession) ?: startSession()
    }

    fun selectRecipeOption(option: RecipeOption, selection: RecipeRequestSelection) {
        if (!canReplacePreparedRecipe(_cookingState.value.status)) {
            emitUiEvent(
                if (L.isTr) "Devam eden pişirmeyi bitirmeden yeni bir tarif hazırlayamazsın."
                else "Finish the current cooking session before preparing another recipe."
            )
            return
        }
        if (inventoryRecipeRequest != null && !option.canPrepareFromPantry) {
            emitUiEvent(
                if (L.isTr) "Bu fikir mevcut stoktan hazırlanamaz. Eksikleri tamamladıktan sonra tekrar dene."
                else "This idea cannot be prepared from the current pantry. Resolve its shortages and try again."
            )
            return
        }
        viewModelScope.launch {
            _planState.value = PlanState.Loading(PlanStage.COOKING_PLAN)
            try {
                executeAiWithProvider { provider ->
                    val hw = _hw.value
                    val stoveType = selectedStoveType()
                    val selectedBill: List<PlannedIngredientDto> = if (inventoryRecipeRequest == null) {
                        emptyList()
                    } else {
                        SelectedRecipeBill.scaled(option.proposedIngredients, selection.servings, option.servings)
                    }
                    val selectedIngredients = if (inventoryRecipeRequest == null) {
                        _chips.value
                    } else {
                        SelectedRecipeBill.names(selectedBill)
                    }
                    val normalized = normalizeCookingPlanWithSequencing(provider.generateCookingPlan(
                        CookingPlanRequest(
                            recipeName = option.name,
                            ingredients = selectedIngredients,
                            equipment = _selectedEquipment.value,
                            servings = selection.servings,
                            stoveType = stoveType,
                            stoveMaxLevel = hw.stovePowerMax,
                            ovenAvailable = hw.ovenAvailable,
                            ovenHasFan = hw.ovenHasFan,
                            airfryerAvailable = "airfryer" in _selectedEquipment.value,
                            dietType = dietSettings.value.dietType,
                            allergies = dietSettings.value.allergies,
                            language = language.value,
                            inventoryLines = if (inventoryRecipeRequest == null) emptyList() else _inventory.value.map {
                                "${it.quantity} ${it.unit} ${it.originalName}"
                            },
                            selectedRecipeIngredients = selectedBill
                        )
                    ).requireValue())
                    val plan = normalized.plan
                    PlanNormalizationDiagnostics.log(normalized.sequencing)
                    val validation = CookingPlanValidator(_selectedEquipment.value, hw.stovePowerMax, stoveType, hw.ovenAvailable, _selectedEquipment.value.contains("airfryer"), dietSettings.value.dietType, dietSettings.value.allergies, selection.servings).validate(plan)
                    PlanValidationDiagnostics.logValidation(validation)
                    if (!validation.valid) {
                        AppLogger.w("PlanValidation", validation.errors.joinToString("_") { it.type.name })
                        throw PlanValidationException(validation.errors)
                    }
                    val usagePlan = if (inventoryRecipeRequest == null) {
                        com.agentickitchen.shared.inventory.InventoryUsagePlan(emptyList(), emptyList())
                    } else {
                        InventoryWorkflow.planUsage(plan, _inventory.value, reservedQuantities())
                    }
                    val contract = if (inventoryRecipeRequest == null) {
                        null
                    } else {
                        SelectedRecipeContractValidator.validate(selectedBill, plan.ingredients)
                    }
                    PlanInventoryDiagnostics.logContract(
                        contract,
                        expectedCount = selectedBill.size,
                        planCount = plan.ingredients.size,
                        optionShortageCount = option.shortages.size,
                        planShortageCount = usagePlan.shortages.size,
                        allowedMissing = inventoryRecipeRequest?.maxMissingStaples ?: 0,
                        strict = inventoryRecipeRequest?.strictStock == true
                    )
                    if (contract != null && !contract.valid) {
                        throw ProviderFailure("INVENTORY", ProviderFailureCategory.CONSTRAINT_CONFLICT)
                    }
                    val allowedMissing = inventoryRecipeRequest?.maxMissingStaples ?: 0
                    if (
                        inventoryRecipeRequest?.strictStock == true && usagePlan.shortages.isNotEmpty() ||
                        inventoryRecipeRequest?.strictStock == false && usagePlan.shortages.size > allowedMissing
                    ) {
                        throw ProviderFailure("INVENTORY", ProviderFailureCategory.CONSTRAINT_CONFLICT)
                    }
                    val target = targetTimeResolver.resolve(selection.targetTime).getOrElse { throw it }
                    val readyTimeIso = target.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                    val sessionId = UUID.randomUUID().toString()
                    val session = RecipeSession(sessionId, readyTimeIso, plan.ingredients.map { IngredientAmount(slugify(it.name), quantityToGrams(it.quantity, it.unit)) }, "kitchen", plan.steps.map { RecipeStep(it.id, it.type, it.resource, it.targetTemperatureC, it.durationSeconds, it.instruction, it.dependsOn) })
                    val result = orchestrator.startSession(session)
                    historyRepo.insertRecipe(session.sessionId, option.name, plan.ingredients.joinToString { "${it.quantity} ${it.unit} ${it.name}" }, ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), "started")
                    loadHistory()
                    cookingTicker?.cancel()
                    recentCookingTurns.clear()
                    _cookingState.value = preparedCookingState(option.name)
                    _planState.value = activeRecipeState(
                        sessionId,
                        option,
                        result.events,
                        selection.servings,
                        readyTimeIso,
                        plan,
                        usagePlan.usages,
                        usagePlan.shortages
                    )
                    persistActiveSession()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (e: Exception) {
                val message = if (e is PlanValidationException) readerSafePlanValidationError(e.validationErrors) else readerSafeCurrentProviderError(e)
                emitUiEvent(message)
                _planState.value = PlanState.Error(
                    message,
                    canUseOffline = CookingProviderSelection.normalize(_hw.value.aiProvider) == CookingProviderSelection.Gemini,
                    stage = PlanStage.COOKING_PLAN
                )
            }
        }
    }

    private fun getActiveProvider(): KitchenAiProvider? {
        return CookingProviderSelection.provider(providerFactory, _hw.value)
    }

    private fun selectedStoveType(): String = when {
        "gas" in _selectedEquipment.value -> "gas"
        "elec" in _selectedEquipment.value -> "electric"
        "camping" in _selectedEquipment.value -> "gas"
        else -> "none"
    }

    private fun missingProviderFailure(providerId: String = _hw.value.aiProvider): AiResult.Failure {
        val normalized = CookingProviderSelection.normalize(providerId)
        val failureType = if (normalized == CookingProviderSelection.Gemini) {
            AiFailureType.MissingCredential
        } else {
            AiFailureType.ProviderUnavailable
        }
        return AiResult.Failure(
            type = failureType,
            retryable = false,
            userMessage = failureType.userMessageRes
        )
    }

    private suspend fun <T> executeAiWithProvider(action: suspend (KitchenAiProvider) -> T): T {
        val provider = getActiveProvider() ?: throw AiRequestException(
            missingProviderFailure(_hw.value.aiProvider)
        )
        return action(provider)
    }

    private fun readerSafeCurrentProviderError(error: Throwable): String =
        if (CookingProviderSelection.normalize(_hw.value.aiProvider) == CookingProviderSelection.Free) {
            if (L.isTr) {
                "Çevrimdışı mod bu isteği tamamlayamadı. Gemini kullanmak için Ayarlar'dan Gemini'yi seç."
            } else {
                "Offline mode could not complete this request. Select Gemini in Settings to use Gemini."
            }
        } else {
            readerSafeAiError(error)
        }

    private fun <T> AiResult<T>.requireValue(): T = when (this) {
        is AiResult.Success -> value
        is AiResult.Failure -> throw AiRequestException(this)
    }

    private fun logAiFailure(feature: String, error: Throwable) {
        val message = if (error is AiRequestException) {
            "provider=${CookingProviderSelection.normalize(_hw.value.aiProvider)} category=${error.failure.type}"
        } else if (error is ProviderFailure) {
            "provider=${error.providerId} status=${error.statusCode ?: "none"} category=${error.category} responseLength=${error.responseLength}"
        } else {
            "category=${error::class.simpleName ?: "UNKNOWN"}"
        }
        AppLogger.w("AI-$feature", message)
    }

    fun useOfflineMode() {
        saveHardwareSettings(_hw.value.copy(aiProvider = CookingProviderSelection.Free))
        emitUiEvent(if (L.isTr) "Çevrimdışı mod seçildi." else "Offline mode selected.")
        if (_chips.value.isNotEmpty()) startSession()
    }

    fun askIngredientAgent(question: String) {
        val currentState = _planState.value
        if (currentState is PlanState.RecipeActive) {
            _planState.value = currentState.copy(agentChatResponse = if (L.isTr) "Mutfak asistanı düşünüyor..." else "The kitchen assistant is thinking...")
            viewModelScope.launch {
                try {
                    executeAiWithProvider { provider ->
                        val activeOperation = _cookingState.value.active.firstOrNull()
                        val currentStep = activeOperation?.event?.instruction
                            ?: currentState.events.firstOrNull()?.instruction
                            ?: if (L.isTr) "Henüz etkin adım yok." else "No active step yet."
                        val plan = currentState.cookingPlan ?: throw IllegalStateException("Validated plan missing")
                        val result = provider.askCookingAssistant(
                            CookingChatRequest(
                                recipeName = currentState.recipe.name,
                                plan = plan,
                                currentStep = currentStep,
                                elapsedSeconds = _cookingState.value.elapsedSeconds,
                                resource = activeOperation?.event?.resource,
                                recentTurns = recentCookingTurns.toList(),
                                question = question,
                                language = language.value
                            )
                        )
                        val response = result.requireValue()
                        val visibleAnswer = if (
                            (result as? AiResult.Success)?.provider == com.agentickitchen.shared.ai.AiProviderId.FREE
                        ) {
                            "${if (L.isTr) "Çevrimdışı" else "Offline"} · ${response.answer}"
                        } else {
                            response.answer
                        }
                        rememberCookingTurn("user", question)
                        rememberCookingTurn("assistant", response.answer)
                        _planState.value = currentState.copy(agentChatResponse = visibleAnswer)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (e: Exception) {
                    _planState.value = currentState.copy(agentChatResponse = readerSafeCurrentProviderError(e))
                }
            }
        }
    }

    private fun rememberCookingTurn(role: String, text: String) {
        recentCookingTurns.addLast(CookingChatTurn(role, text))
        while (recentCookingTurns.size > 6) recentCookingTurns.removeFirst()
    }

    fun beginKitchenScan() {
        kitchenScanCandidates = emptyList()
        kitchenScanLocations = emptySet()
        _kitchenScanState.value = KitchenScanState.Review(emptyList(), emptySet())
    }

    fun updateKitchenScanDraft(candidates: List<LocatedShoppingCandidate>) {
        if (_kitchenScanState.value is KitchenScanState.Loading) return
        kitchenScanCandidates = candidates
        _kitchenScanState.value = KitchenScanState.Review(candidates, kitchenScanLocations)
    }

    fun scanKitchenPhoto(image: Bitmap, location: PantryLocation) {
        viewModelScope.launch {
            _kitchenScanState.value = KitchenScanState.Loading(location, kitchenScanCandidates, kitchenScanLocations)
            try {
                val response = executeAiWithProvider { provider ->
                    provider.scanShoppingPhoto(
                        ShoppingPhotoRequest(
                            image = encodeKitchenImage(image),
                            language = language.value
                        )
                    ).requireValue()
                }
                val extracted = response.items
                    .filter { it.displayName.isNotBlank() }
                    .map { LocatedShoppingCandidate(it, location) }
                kitchenScanCandidates = kitchenScanCandidates + extracted
                kitchenScanLocations = kitchenScanLocations + location
                _kitchenScanState.value = KitchenScanState.Review(
                    kitchenScanCandidates,
                    kitchenScanLocations
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logAiFailure("KitchenScan", error)
                _kitchenScanState.value = KitchenScanState.Error(
                    kitchenScanCandidates,
                    kitchenScanLocations,
                    readerSafeCurrentProviderError(error)
                )
            }
        }
    }

    fun confirmKitchenScan(candidates: List<LocatedShoppingCandidate>): Boolean {
        val timestamp = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val plan = KitchenScanImportPlanner.plan(
            existing = _inventory.value,
            candidates = candidates,
            timestamp = timestamp,
            idFactory = { UUID.randomUUID().toString() }
        )
        if (plan.conflicts.isNotEmpty()) {
            kitchenScanCandidates = candidates
            _kitchenScanState.value = KitchenScanState.Review(
                candidates,
                kitchenScanLocations,
                plan.conflicts
            )
            return false
        }
        if (plan.mutations.isEmpty()) return false
        inventoryRepository.applyMutations(plan.mutations)
        refreshInventory()
        clearKitchenScan()
        emitUiEvent(if (L.isTr) "Mutfak taraması stoğa eklendi." else "Kitchen scan added to your inventory.")
        return true
    }

    fun clearKitchenScan() {
        kitchenScanCandidates = emptyList()
        kitchenScanLocations = emptySet()
        _kitchenScanState.value = KitchenScanState.Idle
    }

    fun clearScannedIngredients() { _scannedIngredients.value = null }

    fun scanIngredients(image: Bitmap) {
        viewModelScope.launch {
            _scannedIngredients.value = null
            try {
                val provider = getActiveProvider() ?: throw AiRequestException(
                    missingProviderFailure(_hw.value.aiProvider)
                )
                val result = provider.scanShoppingPhoto(
                    ShoppingPhotoRequest(
                        image = encodeKitchenImage(image),
                        language = language.value
                    )
                ).requireValue()
                val items = result.items.map { it.displayName.trim() }.filter(String::isNotBlank)
                if (items.isEmpty()) throw AiRequestException(
                    AiResult.Failure(
                        AiFailureType.InvalidResponse,
                        true,
                        AiFailureType.InvalidResponse.userMessageRes
                    )
                )
                _scannedIngredients.value = items
            } catch (error: CancellationException) {
                throw error
            } catch (e: Exception) {
                logAiFailure("ScanIngr", e)
                if (e is AiRequestException && e.failure.type == AiFailureType.MissingCredential) {
                    _aiError.value = "API_KEY_MISSING"
                } else if (e is AiRequestException && e.failure.type in setOf(AiFailureType.QuotaExceeded, AiFailureType.RateLimited)) {
                    _aiError.value = "QUOTA_EXCEEDED"
                } else {
                    _aiError.value = "SCAN_FAILED"
                }
                _scannedIngredients.value = listOf("__ERROR__")
            }
        }
    }

    fun checkVisionAgent(image: Bitmap) {
        val currentState = _planState.value as? PlanState.RecipeActive ?: return

        viewModelScope.launch {
            try {
                val activeOperation = _cookingState.value.active.firstOrNull()
                val response = executeAiWithProvider { provider ->
                    provider.inspectCookingPhoto(
                        CookingPhotoRequest(
                            recipeName = currentState.recipe.name,
                            plan = currentState.cookingPlan ?: throw IllegalStateException("Validated plan missing"),
                            currentStep = activeOperation?.event?.instruction
                                ?: currentState.events.firstOrNull()?.instruction.orEmpty(),
                            elapsedSeconds = _cookingState.value.elapsedSeconds,
                            resource = activeOperation?.event?.resource,
                            recentTurns = recentCookingTurns.toList(),
                            question = if (L.isTr) "Yemeğin durumunu ve güvenli sonraki adımı değerlendir." else "Assess the food and the safe next action.",
                            image = encodeKitchenImage(image),
                            language = language.value
                        )
                    ).requireValue()
                }
                val text = listOfNotNull(
                    response.visibleObservation,
                    response.immediateAction,
                    response.heatAdjustment,
                    response.safetyWarning,
                    response.uncertainty
                ).filter(String::isNotBlank).joinToString("\n\n")
                _planState.value = currentState.copy(visionScanResponse = text)
            } catch (error: CancellationException) {
                throw error
            } catch (e: Exception) {
                _planState.value = currentState.copy(visionScanResponse = readerSafeCurrentProviderError(e))
            }
        }
    }

    private fun encodeKitchenImage(bitmap: Bitmap): KitchenImage {
        val maxDimension = 1_800
        val scale = (maxDimension.toFloat() / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        return try {
            val output = java.io.ByteArrayOutputStream()
            check(scaled.compress(Bitmap.CompressFormat.JPEG, 85, output)) { "Image encoding failed" }
            KitchenImage(output.toByteArray(), "image/jpeg")
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    fun clearAgentChat() {
        val currentState = _planState.value as? PlanState.RecipeActive ?: return
        _planState.value = currentState.copy(agentChatResponse = null)
    }

    fun clearVisionResponse() {
        val currentState = _planState.value as? PlanState.RecipeActive ?: return
        _planState.value = currentState.copy(visionScanResponse = null)
    }

    fun saveHardwareSettings(hw: HardwareSettings) {
        val normalized = hw.copy(aiProvider = CookingProviderSelection.normalize(hw.aiProvider))
        _hw.value = normalized
        prefs.saveHardwareSettings(normalized)
        _aiConnectionStatus.value = if (
            normalized.aiProvider == CookingProviderSelection.Gemini &&
            normalized.geminiApiKey.isBlank()
        ) {
            AiConnectionStatus.NOT_CONFIGURED
        } else {
            _aiConnectionStatus.value
        }
        refreshPantryIntel()
    }

    fun saveApiKey(key: String) {
        saveHardwareSettings(
            _hw.value.copy(
                geminiApiKey = key,
                aiProvider = CookingProviderSelection.Gemini
            )
        )
    }

    fun testAiConnection(settings: HardwareSettings = _hw.value) {
        val normalized = settings.copy(aiProvider = CookingProviderSelection.normalize(settings.aiProvider))
        if (normalized.aiProvider == CookingProviderSelection.Gemini && normalized.geminiApiKey.isBlank()) {
            _aiConnectionStatus.value = AiConnectionStatus.NOT_CONFIGURED
            return
        }
        _aiConnectionStatus.value = AiConnectionStatus.TESTING
        viewModelScope.launch {
            val result = providerFactory.provider(normalized)?.testConnection()
                ?: missingProviderFailure(normalized.aiProvider)
            _aiConnectionStatus.value = aiConnectionStatusFor(result)
        }
    }

    fun saveDietSettings(diet: DietSettings) {
        dietSettings.value = diet
        prefs.saveDietSettings(diet)
        refreshPantryIntel()
    }

    fun setTheme(t: String) { 
        theme.value = t
        prefs.saveTheme(t)
    }
    fun setLanguage(lang: String) {
        val normalizedLanguage = L.normalize(lang)
        language.value = normalizedLanguage
        L.applyLanguage(normalizedLanguage)
        prefs.saveLanguage(normalizedLanguage)
    }

    private fun loadEquipment() = prefs.equipment()
    private fun refreshPantryIntel() {
        _pantryIntel.value = pantryIntelAgent.analyze(
            ingredients = _chips.value,
            equipment = _selectedEquipment.value,
            dietType = dietSettings.value.dietType
        )
    }

    private fun loadHardwareSettings(): HardwareSettings {
        val stored = prefs.hardwareSettings()
        return stored.copy(aiProvider = CookingProviderSelection.normalize(stored.aiProvider))
    }

    private fun quantityToGrams(quantity: Double, unit: String): Int =
        runCatching { InventoryUnits.normalize(quantity, unit).quantity.toInt().coerceAtLeast(1) }
            .getOrElse { quantity.toInt().coerceAtLeast(1) }


    private fun slugify(name: String) = name.lowercase().replace("ğ", "g").replace("ü", "u").replace("ş", "s").replace("ı", "i").replace("ö", "o").replace("ç", "c").replace(Regex("[^a-z0-9]"), "_")
}
