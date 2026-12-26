package com.noop.ingest

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import com.noop.core.CoreFood
import com.noop.core.SwiftCore
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Fork (DX23876), decision 2026-11-08: the food log and Health Connect. Writes one [NutritionRecord] per entry, and
 * one per logged pot portion (the sum of its ingredient entries, named after the pot, its id kept on every entry of
 * the portion), and deletes or rewrites it with them, as `FoodHealthSync` does with Apple Health; reads other apps' nutrition as daily
 * totals, one app per day, into the shared core (`food.importHealth`). Records this app wrote are skipped on
 * read, so a meal logged here is never counted twice.
 */
object FoodHealthConnect {
    const val PREF_WRITE = "food.health.write.enabled"
    const val PREF_PREFERRED_SOURCE = "nutrition.preferredHealthSource"
    private const val WINDOW_DAYS = 30L

    val READ: Set<String> = setOf(HealthPermission.getReadPermission(NutritionRecord::class))
    val WRITE: Set<String> = setOf(HealthPermission.getWritePermission(NutritionRecord::class))
    internal val NUTRITION_PERMISSIONS = READ + WRITE

    private fun client(context: Context): HealthConnectClient? =
        if (HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE) HealthConnectClient.getOrCreate(context) else null

    internal suspend fun granted(context: Context): Set<String> =
        runCatching { client(context)?.permissionController?.getGrantedPermissions() ?: emptySet() }.getOrDefault(emptySet())

    private fun writeEnabled(context: Context) =
        com.noop.ui.NoopPrefs.of(context).getBoolean(PREF_WRITE, true)

    private fun mealType(meal: String?): Int = when (meal) {
        "breakfast" -> MealType.MEAL_TYPE_BREAKFAST
        "lunch" -> MealType.MEAL_TYPE_LUNCH
        "dinner" -> MealType.MEAL_TYPE_DINNER
        "snack" -> MealType.MEAL_TYPE_SNACK
        else -> MealType.MEAL_TYPE_UNKNOWN
    }

    internal fun record(entry: CoreFood.Entry, zone: ZoneId = ZoneId.systemDefault()): NutritionRecord =
        record(entry.totals, entry.loggedAt, entry.name, entry.meal, "noop-food-${entry.id}", zone)

    /** One meal from a pot portion's entries: their totals summed, at the earliest of them, named [name]. */
    internal fun portionRecord(portionId: String, entries: List<CoreFood.Entry>, name: String,
                               zone: ZoneId = ZoneId.systemDefault()): NutritionRecord {
        val totals = HashMap<String, Double>()
        for (entry in entries) for ((key, value) in entry.totals) totals[key] = (totals[key] ?: 0.0) + value
        return record(totals, entries.minOf { it.loggedAt }, name, entries.first().meal, "noop-portion-$portionId", zone)
    }

    private fun record(t: Map<String, Double>, loggedAt: Long, name: String, meal: String?, clientId: String,
                       zone: ZoneId): NutritionRecord {
        fun g(key: String) = t[key]?.let { Mass.grams(it) }
        fun mg(key: String) = t[key]?.let { Mass.grams(it / 1_000.0) }
        fun ug(key: String) = t[key]?.let { Mass.grams(it / 1_000_000.0) }
        val start = Instant.ofEpochSecond(loggedAt)
        val offset = zone.rules.getOffset(start)
        return NutritionRecord(
            startTime = start, startZoneOffset = offset, endTime = start.plusSeconds(60), endZoneOffset = offset,
            name = name, mealType = mealType(meal),
            energy = t["energy_kcal"]?.let { Energy.kilocalories(it) },
            protein = g("protein_g"), totalCarbohydrate = g("carbs_g"), totalFat = g("fat_g"), dietaryFiber = g("fiber_g"),
            sugar = g("sugar_g"), saturatedFat = g("sat_fat_g"), monounsaturatedFat = g("mono_fat_g"),
            polyunsaturatedFat = g("poly_fat_g"), cholesterol = mg("cholesterol_mg"), sodium = mg("sodium_mg"),
            potassium = mg("potassium_mg"), calcium = mg("calcium_mg"), magnesium = mg("magnesium_mg"),
            phosphorus = mg("phosphorus_mg"), iron = mg("iron_mg"), zinc = mg("zinc_mg"), iodine = ug("iodine_ug"),
            copper = mg("copper_mg"), manganese = mg("manganese_mg"), vitaminA = ug("vitamin_a_ug"),
            vitaminD = ug("vitamin_d_ug"), vitaminE = mg("vitamin_e_mg"), vitaminK = ug("vitamin_k_ug"),
            thiamin = mg("thiamin_mg"), riboflavin = mg("riboflavin_mg"), niacin = mg("niacin_mg"),
            vitaminB6 = mg("vitamin_b6_mg"), folate = ug("folate_ug"), vitaminB12 = ug("vitamin_b12_ug"),
            vitaminC = mg("vitamin_c_mg"), pantothenicAcid = mg("pantothenic_mg"), biotin = ug("biotin_ug"),
            metadata = Metadata(clientRecordId = clientId),
        )
    }

    /** Writes new entries and stores each record id in the food log: a single entry as its own meal, the entries of
     *  one pot portion together as one meal named after the pot, its id on every entry of the portion. */
    suspend fun wrote(context: Context, entries: List<CoreFood.Entry>) {
        val client = client(context) ?: return
        if (entries.isEmpty() || !writeEnabled(context) || !granted(context).containsAll(WRITE)) return
        val singles = entries.filter { it.portionId == null }
        val portions = entries.filter { it.portionId != null }.groupBy { it.portionId!! }
        val potNames = if (portions.isEmpty()) emptyMap() else com.noop.core.CoreFoodBlock.dishNames()
        runCatching {
            if (singles.isNotEmpty()) {
                val ids = client.insertRecords(singles.map { record(it) }).recordIdsList
                singles.zip(ids).forEach { (entry, id) -> CoreFood.setHealthId(entry.id, id) }
            }
            for ((portion, list) in portions.toSortedMap()) {
                val name = list.first().recipeId?.let { potNames[it] } ?: list.first().name
                val id = client.insertRecords(listOf(portionRecord(portion, list, name))).recordIdsList.firstOrNull() ?: continue
                list.forEach { CoreFood.setHealthId(it.id, id) }
            }
        }
    }

    /** Deletes the records of removed entries; a portion's one record goes once, whichever of its entries name it. */
    suspend fun removed(context: Context, entries: List<CoreFood.Entry>) {
        val client = client(context) ?: return
        val ids = entries.mapNotNull { it.healthId }.distinct()
        if (ids.isEmpty() || !granted(context).containsAll(WRITE)) return
        runCatching { client.deleteRecords(NutritionRecord::class, recordIdsList = ids, clientRecordIdsList = emptyList()) }
    }

    /** An edited entry: the old record goes, the new one is written. An ingredient of a pot portion rewrites the
     *  portion's one meal from all its entries as stored now. */
    suspend fun replaced(context: Context, old: CoreFood.Entry, new: CoreFood.Entry) {
        val portion = new.portionId ?: old.portionId
        if (portion != null) {
            removed(context, listOf(old))
            rewrote(context, setOf(portion))
            return
        }
        removed(context, listOf(old))
        wrote(context, listOf(new.copy(healthId = null)))
    }

    /** The pot portions whose entries changed (a pot edited with its logged portions): each one's meal is removed and
     *  written again from its entries as stored now; a portion with no entries left is only removed. */
    suspend fun rewrote(context: Context, portions: Set<String>, removedEntries: List<CoreFood.Entry> = emptyList()) {
        removed(context, removedEntries)
        if (portions.isEmpty()) return
        val current = com.noop.core.CoreFoodBlock.portionEntries(portions)
        removed(context, current)
        wrote(context, current.map { it.copy(healthId = null) })
    }

    /** Other apps' nutrition for the last 30 days as daily totals per app, into the shared core. */
    suspend fun importDays(context: Context) {
        val client = client(context) ?: return
        if (!SwiftCore.available || !granted(context).containsAll(READ)) return
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val from = today.minusDays(WINDOW_DAYS - 1)
        val filter = TimeRangeFilter.between(from.atStartOfDay(zone).toInstant(), today.plusDays(1).atStartOfDay(zone).toInstant())
        data class Sum(var kcal: Double = 0.0, var protein: Double = 0.0, var carbs: Double = 0.0, var fat: Double = 0.0)
        val sums = HashMap<Pair<String, String>, Sum>()
        // Caffeine other apps logged, each record with its time, for the journal (journal plan 2026-12-07).
        val caffeine = JSONArray()
        val own = context.packageName
        var token: String? = null
        val ok = runCatching {
            do {
                val page = client.readRecords(ReadRecordsRequest(NutritionRecord::class, filter, pageToken = token))
                for (r in page.records) {
                    val app = r.metadata.dataOrigin.packageName
                    if (app == own) continue
                    val day = r.startTime.atZone(r.startZoneOffset ?: ZoneOffset.UTC).withZoneSameInstant(zone).toLocalDate().toString()
                    val sum = sums.getOrPut(day to app) { Sum() }
                    sum.kcal += r.energy?.inKilocalories ?: 0.0
                    sum.protein += r.protein?.inGrams ?: 0.0
                    sum.carbs += r.totalCarbohydrate?.inGrams ?: 0.0
                    sum.fat += r.totalFat?.inGrams ?: 0.0
                    val mg = r.caffeine?.inMilligrams ?: 0.0
                    if (mg > 0) caffeine.put(JSONObject().put("kind", "caffeine").put("id", r.metadata.id)
                        .put("start", r.startTime.epochSecond).put("value", mg))
                }
                token = page.pageToken
            } while (!token.isNullOrEmpty())
        }.isSuccess
        // A failed read is not an empty one: only a complete read may replace the stored window.
        if (!ok) return
        val rows = JSONArray()
        sums.forEach { (key, sum) ->
            rows.put(JSONObject().put("day", key.first).put("source", key.second).put("calories", sum.kcal)
                .put("protein", sum.protein).put("carbs", sum.carbs).put("fat", sum.fat))
        }
        val preferred = com.noop.ui.NoopPrefs.of(context).getString(PREF_PREFERRED_SOURCE, "") ?: ""
        SwiftCore.call("food.importHealth", JSONObject().put("rows", rows).put("preferred", preferred)
            .put("from", from.toString()).put("to", today.toString()).toString())
        // The window's caffeine replaces what Health Connect gave the journal before; a failed read never got here.
        SwiftCore.call("journal.health", com.noop.core.CoreJournal.base(context).put("samples", caffeine)
            .put("from", from.toString()).put("to", today.toString()).toString())
    }
}
