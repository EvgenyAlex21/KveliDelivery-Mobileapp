package com.kvelidelivery.app.data

import java.time.DayOfWeek
import com.kvelidelivery.app.cloud.BusinessDayClock
import java.util.UUID
import kotlin.math.max

object ListProcessor {

    private val ADDRESS_INDEX: Map<String, String> by lazy { buildAddressIndex() }

    @Volatile
    var employeeStore: EmployeeStore? = null

    private fun capitalizeFirstLetter(value: String): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return trimmed
        return trimmed.replaceFirstChar { first ->
            if (first.isLowerCase()) first.titlecase(java.util.Locale("ru")) else first.toString()
        }
    }

    private fun normalize(text: String?): String {
        if (text.isNullOrBlank()) return ""
        var t = text.lowercase().trim()
        t = t.replace(Regex("[()\\[\\]{}]"), " ")
        t = t.replace(Regex("[-–—]"), " ")
        t = t.replace(Regex("^[\\s:;,.]+|[\\s:;,.]+$"), " ")
        t = t.replace(Regex("\\s+"), " ")
        t = t.replace('ё', 'е')
        return t.trim()
    }

    private fun buildAddressIndex(): Map<String, String> {
        val index = mutableMapOf<String, String>()
        for ((district, addresses) in AddressData.DISTRICTS) {
            for (addr in addresses) {
                val norm = normalize(addr)
                index[norm] = district
                var short = norm.replace(Regex("\\b(проспект|бульвар|улица|ул\\.?|пр\\.?|б-р|музыканта)\\b"), "").trim()
                short = short.replace(Regex("\\s+"), " ")
                if (short.isNotEmpty() && short != norm) {
                    index[short] = district
                }
            }
        }
        return index
    }

    private val MANAGER_NAME_KEYS = setOf("даша", "дарья", "артур", "лия", "лиа")

    private fun managerRoleForName(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val tokens = normalize(name).split(Regex("[^\\p{L}\\p{N}]+"))
        return if (tokens.any { it in MANAGER_NAME_KEYS }) "мен" else null
    }

    private val SLOT_ORDER = listOf("22:00", "23:00", "00:00", "01:00")

    fun getTimeSlots(mode: SlotMode = SlotMode.AUTO): List<String> {
        return when (mode) {
            SlotMode.UNTIL_01 -> listOf("22:00", "23:00", "00:00", "01:00")
            SlotMode.UNTIL_23 -> listOf("22:00", "23:00")
            SlotMode.AUTO -> {
                val weekday = BusinessDayClock.current().dayOfWeek
                if (weekday == DayOfWeek.FRIDAY || weekday == DayOfWeek.SATURDAY) {
                    listOf("22:00", "23:00", "00:00", "01:00")
                } else {
                    listOf("22:00", "23:00")
                }
            }
        }
    }

    fun getTimeSlots(extended: Boolean): List<String> =
        getTimeSlots(if (extended) SlotMode.UNTIL_01 else SlotMode.AUTO)

    fun getDefaultMainTime(mode: SlotMode = SlotMode.AUTO): String = getTimeSlots(mode).last()

    fun getDefaultMainTime(extended: Boolean): String =
        getDefaultMainTime(if (extended) SlotMode.UNTIL_01 else SlotMode.AUTO)

    fun getDeliveryDefaultTime(): String = "22:00"

    fun hourToSlot(h: Int): String? = when (h) {
        22, 10 -> "22:00"
        0, 24 -> "00:00"
        1 -> "01:00"
        23 -> "23:00"
        else -> null
    }

    fun getEffectiveTimeSlots(mode: SlotMode, peopleSlots: Collection<String> = emptyList()): List<String> {
        val base = getTimeSlots(mode)
        val extra = peopleSlots.filter { it in SLOT_ORDER }
        return (base + extra)
            .distinct()
            .sortedBy { SLOT_ORDER.indexOf(it).let { i -> if (i < 0) 100 else i } }
    }

    fun getEffectiveTimeSlots(extended: Boolean, peopleSlots: Collection<String> = emptyList()): List<String> =
        getEffectiveTimeSlots(if (extended) SlotMode.UNTIL_01 else SlotMode.AUTO, peopleSlots)

    fun clampSlotToAllowed(
        slot: String?,
        mode: SlotMode,
        peopleSlots: Collection<String> = emptyList()
    ): String {
        val allowed = getEffectiveTimeSlots(mode, peopleSlots)
        if (slot.isNullOrBlank()) return allowed.last()
        if (slot in allowed) return slot
        return allowed.last()
    }

    fun clampSlotToAllowed(
        slot: String?,
        extended: Boolean,
        peopleSlots: Collection<String> = emptyList()
    ): String = clampSlotToAllowed(slot, if (extended) SlotMode.UNTIL_01 else SlotMode.AUTO, peopleSlots)

    private fun partialRatio(s1: String, s2: String): Int {
        if (s1.isEmpty() || s2.isEmpty()) return 0
        val shorter = if (s1.length < s2.length) s1 else s2
        val longer = if (s1.length < s2.length) s2 else s1
        var best = 0
        for (i in 0..longer.length - shorter.length) {
            var matches = 0
            for (j in shorter.indices) {
                if (shorter[j] == longer[i + j]) matches++
            }
            best = max(best, (matches * 100) / shorter.length)
        }
        if (longer.contains(shorter)) best = max(best, 90)
        return best
    }

    private fun tokenSetRatio(s1: String, s2: String): Int {
        val tokens1 = s1.split(" ").filter { it.isNotEmpty() }.toSet()
        val tokens2 = s2.split(" ").filter { it.isNotEmpty() }.toSet()
        if (tokens1.isEmpty() || tokens2.isEmpty()) return 0
        val intersection = tokens1.intersect(tokens2).size
        val union = tokens1.union(tokens2).size
        return (intersection * 100) / union
    }

    fun findDistrict(addressStr: String?): String? {
        if (addressStr.isNullOrBlank()) return null
        val norm = normalize(addressStr)
        if ("кугеси" in norm) return "КУГЕСИ"
        if ("композитора максимова" in norm) return "ЮЗР"
        if ("мир всем" in norm) return "НЮР"
        if ("институт образования" in norm || "стажерка" in norm || "стажёрка" in norm) return "СЗР"
        if ("стартовая" in norm) return "НОВЫЙ"
        if (("зелен" in norm || "зелён" in norm) && ("бульвар" in norm || Regex("\\bб\\s*зелен").containsMatchIn(norm))) return "НЧК"
        if ("ленинского комсомола" in norm || "кома" in norm) return "НЮР"
        if (Regex("(?iu)9\\s*пятилетк(?:а|и)\\s+\\d").containsMatchIn(norm)) return "НЮР"
        if ("обиковская" in norm) return "НЮР"
        if ("асламаса" in norm || "бажова" in norm || "солнечный" in norm || "трактор" in norm) return "НЮР"
        if ("николаева" in norm || "колян" in norm || "воробьев" in norm || "воробьева" in norm || "купца ефремова" in norm || "бульвар юности" in norm) {
            if ("бульвар юности" in norm) return "СЗР"
            return "ЦЕНТР"
        }
        if ("волжский" in norm) return "СЗР"
        if ("таможня" in norm) return "НЮР"
        if (Regex("\\b1935\\b").containsMatchIn(norm)) return "ЦЕНТР"
        if ("горького" in norm && "максима" in norm) return "СЗР"
        if ("бх" in norm || "б х" in norm) return "БОГДАНКА"
        if ("айги" in norm || "геннади" in norm) return "БОГДАНКА"        
        if (listOf("богдан", "б.х", "бх", "кошкино").any { it in norm }) return "БОГДАНКА"
        if ("лебедева" in norm) return "СЗР"
        if (("500" in norm && "чебоксар" in norm) || "500лет" in norm.replace(" ", "")) return "СЗР"
        if (("50" in norm || "50лет" in norm.replace(" ", "") || "50-лет" in norm) &&
            ("октябр" in norm || norm.contains(Regex("50\\s*лет\\s*\\d")) || "50лет" in norm.replace(" ", ""))
        ) return "ЦЕНТР"
        if (listOf("тракторостроител", "трактор", "трктор", "тракт", "прт").any { it in norm }) return "НЮР"
        if ("324" in norm && ("стрелк" in norm || "дивиз" in norm)) return "НЮР"
        if ("универ" in norm || "университетская" in norm) return "СЗР"
        if ("пионер" in norm || "пиорер" in norm) return "НЧК"
        if ("крутов" in norm) return "НЧК"
        if ("обиков" in norm) return "НЮР"
        if ("спиридон" in norm || "мишаня" in norm || "михайлов" in norm) return "СЗР"
        if ("газировка" in norm) return "НЮР"
        if ("кома" in norm && ("лен" in norm || Regex("\\d").containsMatchIn(norm))) return "НЮР"
        if (Regex("лен(инского)?\\s*ком").containsMatchIn(norm)) return "НЮР"
        if ("винокуров" in norm) return "НЧК"
        if ("тукташ" in norm) return "ЦЕНТР"
        if ("болгарстро" in norm || "болгар" in norm) return "НЮР"
        if ("пролетар" in norm) return "НЮР"
        if ("ривер" in norm) return "ЦЕНТР"
        if ("деловой" in norm || ("республик" in norm && "центр" in norm)) return "ЦЕНТР"
        if ("московк" in norm || "московский" in norm) return "СЗР"
        if ("граждан" in norm || "гражд" in norm) return "ЮЗР"
        if ("коллективн" in norm) return "ЮЗР"
        if ("грасис" in norm) return "ЮЗР"
        if (Regex("(?iu)9\\s*пятилетк(?:а|и)\\s+\\d").containsMatchIn(norm)) return "НЮР"
        if ("дементьев" in norm) return "БОГДАНКА"
        if ("токарев" in norm) return "НОВЫЙ"
        if ("рождественск" in norm) return "ЦЕНТР"
        if (Regex("мит+ов").containsMatchIn(norm)) return "ЮЗР"
        if ("текстильщик" in norm) return "ЦЕНТР"
        if ("маршак" in norm) return "ЦЕНТР"
        if (("зелен" in norm || "зелён" in norm) &&
            ("бульвар" in norm || Regex("\\bб\\.?\\s*зелен").containsMatchIn(norm) || Regex("\\d").containsMatchIn(norm))
        ) return "НЧК"
        if (norm == "нчк" || norm == "новичк" || norm == "нович" ||
            norm.matches(Regex("^(нчк|новичк|нович)\\s*$"))
        ) return "НЧК"

        if (norm in ADDRESS_INDEX) return ADDRESS_INDEX[norm]

        for ((syn, full) in AddressData.SYNONYMS) {
            if (syn in norm) {
                val candidate = norm.replace(syn, normalize(full))
                if (candidate in ADDRESS_INDEX) return ADDRESS_INDEX[candidate]
                for ((addrNorm, dist) in ADDRESS_INDEX) {
                    if (syn in addrNorm || normalize(full) in addrNorm) {
                        if (partialRatio(norm, addrNorm) > 68) return dist
                    }
                }
            }
        }

        var bestScore = 0
        var bestDist: String? = null
        for ((addrNorm, dist) in ADDRESS_INDEX) {
            val score = tokenSetRatio(norm, addrNorm)
            if (score > bestScore && score >= 62) {
                bestScore = score
                bestDist = dist
            }
        }
        if (bestDist != null) return bestDist

        bestScore = 0
        bestDist = null
        for ((addrNorm, dist) in ADDRESS_INDEX) {
            val score = partialRatio(norm, addrNorm)
            if (score > bestScore && score >= 72) {
                bestScore = score
                bestDist = dist
            }
        }
        if (bestDist != null) return bestDist

        if ("советская" in norm) return "КУГЕСИ"
        if ("питер" in norm) return "СЗР"
        if ("черныш" in norm) return "ЮЗР"
        if ("неон" in norm) return "СЗР"
        if ("газировка" in norm) return "НЮР"
        if ("кома" in norm && ("лен" in norm || Regex("\\d").containsMatchIn(norm))) return "НЮР"

        employeeStore?.findDistrictByKnown(null, addressStr)?.let { return it }

        return null
    }

    private fun extractInlineTime(text: String): String? {
        val patterns = listOf(
            Regex("\\(до\\s*(\\d{1,2})\\)", RegexOption.IGNORE_CASE),
            Regex("до\\s*(\\d{1,2})", RegexOption.IGNORE_CASE),
            Regex("\\bд[\\s.]*(\\d{1,2})\\b", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val m = p.find(text)
            if (m != null) {
                val h = m.groupValues[1].toIntOrNull() ?: continue
                hourToSlot(h)?.let { return it }
            }
        }
        return null
    }

    private fun splitLineByTimes(line: String): List<Pair<String, String?>> {
        val re = Regex("""(?i)(.+?)(?:\s+до\s*(\d{1,2})(?=\s|$))""")
        val matches = re.findAll(line).toList()
        if (matches.isEmpty()) return listOf(line to null)

        val result = mutableListOf<Pair<String, String?>>()
        var lastEnd = 0
        for (m in matches) {
            val chunk = m.groupValues[1].trim()
            val h = m.groupValues[2].toIntOrNull()
            val slot = h?.let { hourToSlot(it) }
            lastEnd = m.range.last + 1
            if (chunk.isEmpty() || chunk.length < 3) continue
            val low = normalize(chunk)
            val isJunk = low in listOf("девочки", "мальчики", "все", "остальные", "люди", "далее") ||
                (!low.any { it.isDigit() } && low.length < 6 && AddressData.STREET_HINTS.none { it in low })
            if (!isJunk) result.add(chunk to slot)
        }
        if (lastEnd < line.length) {
            val tail = line.substring(lastEnd).trim()
            if (tail.length > 2) {
                val parts = splitMultiplePeople(tail)
                for (part in parts) result.add(part to null)
            }
        }
        if (result.isEmpty()) return listOf(line to null)
        return result
    }

    private fun splitMultiplePeople(text: String): List<String> {
        val t = text.trim()
        if (t.length < 8) return listOf(t)
        val parts = t.split(Regex("""(?<=\d)\s+(?=[А-Яа-яЁёA-Za-z])"""))
            .map { it.trim() }
            .filter { it.length > 2 }
        return if (parts.size >= 2) parts else listOf(t)
    }

    private fun parsePersonLine(line: String): Pair<String?, String?> {
        var trimmed = line.trim()
        trimmed = trimmed.replace(Regex("^[\\s:;,.]+"), "").trim()
        trimmed = trimmed.replace(Regex("\\s*[-–—:]\\s*"), " - ").replace(Regex("\\s+"), " ").trim()
        if (trimmed.isEmpty()) return null to null
        val compactInitial = Regex("""^([А-Яа-яЁёA-Za-z]{1,3}\.[А-Яа-яЁёA-Za-z]{1,3}\.?)\s+(.+)$""").find(trimmed)
        if (compactInitial != null && compactInitial.groupValues[2].any { it.isDigit() }) {
            return compactInitial.groupValues[1].trimEnd('.') to compactInitial.groupValues[2].trim()
        }
        val dotName = Regex("""^([А-Яа-яЁёA-Za-z]{2,12})\.(\S.+)$""").find(trimmed)
        if (dotName != null) {
            val n = dotName.groupValues[1]
            var a = dotName.groupValues[2]
            a = a.replace(Regex("""([А-Яа-яЁёA-Za-z])(\d)"""), "$1 $2")
            return n to a
        }
        trimmed = trimmed.replace(Regex("""([А-Яа-яЁёA-Za-z])(\d)"""), "$1 $2")

        val splitRegex = Regex("\\s*[-–—:]\\s*")
        if (splitRegex.containsMatchIn(trimmed)) {
            val parts = trimmed.split(splitRegex, limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                var name = parts[0].trim()
                var addr = parts[1].trim()
                name = name.replace(Regex("(?i)\\s+до\\s*\\d{1,2}\\s*$"), "").trim()
                val left = normalize(name)
                when {
                    left.endsWith("солнечный") -> {
                        name = name.substringBeforeLast(" ").trim()
                        addr = "Солнечный $addr"
                    }
                    left.endsWith("б х") || left.endsWith("бх") -> {
                        name = name.substringBeforeLast(" ").substringBeforeLast(" ").trim()
                        addr = "БХ $addr"
                    }
                    left.endsWith("лен") && normalize(addr).startsWith("кома") -> {
                        name = name.substringBeforeLast(" ").trim()
                        addr = "Ленинского комсомола " + addr.replace(Regex("(?i)^кома\\s*"), "")
                    }
                    left.endsWith("максима") && normalize(addr).startsWith("горького") -> {
                        name = name.substringBeforeLast(" ").trim()
                        addr = "Максима $addr"
                    }
                }
                addr = addr.replace(Regex("""\s*\(до\s*\d+\)\s*$""", RegexOption.IGNORE_CASE), "").trim()
                val nameIsLatin = name.matches(Regex("""^[A-Za-z0-9_.]+$"""))
                val wordsA = addr.split(" ")
                if (nameIsLatin && wordsA.size >= 2) {
                    val w0 = wordsA[0]
                    val rest = wordsA.drop(1).joinToString(" ")
                    val restLow = rest.lowercase().replace('ё', 'е')
                    if (w0.any { it in 'А'..'я' || it == 'Ё' || it == 'ё' } &&
                        (AddressData.STREET_HINTS.any { it.length > 3 && it in restLow } || rest.any { it.isDigit() })
                    ) {
                        name = w0
                        addr = rest
                    }
                }
                return name to addr
            }
        }

        if (trimmed.matches(Regex("""^(\d+\s*(т|эт|этаж|терраса)|ранер|ранеры|ранеры).*""", RegexOption.IGNORE_CASE))) {
            return null to null
        }

        val words = trimmed.split(" ")
        if (words.size == 1) return null to trimmed

        var addrStart: Int? = null
        for ((i, w) in words.withIndex()) {
            val wLow = w.lowercase().replace('ё', 'е')
            val isStreet = wLow in AddressData.STREET_HINTS ||
                    wLow in listOf("тракор", "трактор", "трктор", "тракт") ||
                    AddressData.STREET_HINTS.any { (it == wLow) || (it.length > 3 && it in wLow) }
            if (w.any { it.isDigit() } || isStreet) {
                addrStart = i
                break
            }
        }

        return when {
            addrStart != null && addrStart > 0 -> {
                var name = words.take(addrStart).joinToString(" ")
                var addr = words.drop(addrStart).joinToString(" ")
                if (normalize(addr).startsWith("кома") && normalize(name).endsWith(" лен")) {
                    name = name.dropLast(4).trim()
                    addr = "Ленинского комсомола " + addr.replace(Regex("(?i)^кома\\s*"), "")
                }
                if (normalize(addr).startsWith("зел") && normalize(name).endsWith(" б")) {
                    name = name.dropLast(2).trim()
                    val greenTail = addr.replaceFirst(Regex("(?iu)^зел[её]ный\\s*"), "")
                    addr = "Бульвар зеленый $greenTail"
                }
                addr = addr.replace(Regex("\\s*\\(до\\s*\\d+\\)\\s*$", RegexOption.IGNORE_CASE), "").trim()
                name.trim() to addr.trim()
            }
            addrStart == 0 -> null to trimmed
            words.size >= 2 -> words[0] to words.drop(1).joinToString(" ")
            else -> null to trimmed
        }
    }

    private fun canonicalAddressKey(value: String?): String {
        var key = normalize(value)
        key = key.replace(Regex("(?i)(^|\\s)(трактор|тракор|трктор|тракт)(?=\\s|$)"), "$1тракторостроителей")
        key = key.replace(Regex("(?i)(^|\\s)тракоростроителей(?=\\s|$)"), "$1тракторостроителей")
        key = key.replace(Regex("\\s+"), " ").trim()
        return key
    }

    fun parseInput(text: String, slotMode: SlotMode = SlotMode.AUTO): List<Person> {
        var cleaned = text.replace(Regex("\\[\\d{2}\\.\\d{2}\\.\\d{4}\\s+\\d{1,2}:\\d{2}\\]\\s*"), "")
        val lines = cleaned.trim().lines()
        val people = mutableListOf<Person>()
        val pendingOwnAddressKeys = mutableSetOf<String>()
        var currentRole: String? = null
        var pendingPersonName: String? = null
        val currentSenderPersonIds = mutableListOf<String>()
        var currentTime: String? = null
        var lastAddedPersonIndex: Int? = null
        var awaitingReplacementAddress = false
        val mainTime = getDefaultMainTime(slotMode)

        val sectionKeywords = mapOf(
            "клининг" to "клин",
            "развоз" to "офф",
            "раннер" to "офф-ран",
            "ранеры" to "офф-ран",
            "караоке" to "кар",
            "доставка" to "дост",
            "кухня" to "кух",
            "хостес" to "хост",
            "хостушки" to "хост",
            "хосты" to "хост",
            "хост" to "хост",
            "милашки" to "хост",
            "офики" to "офф",
            "официант" to "офф",
            "официанты" to "офф",
            "офницы" to "офф",
            "офники" to "офф",
            "офисы" to "офф",
            "офис" to "офф",
            "дети хинкали" to "офф",
            "хинкали" to "офф",
            "вип" to "офф",
            "барменчики" to "бар",
            "бармен" to "бар",
            "бар" to "бар",
            "менеджеры" to "мен",
            "менеджер" to "мен",
            "мен" to "мен"
        )

        val timePatterns = listOf(
            Regex("до\\s*22\\s*:?") to "22:00",
            Regex("до\\s*00\\s*:?") to "00:00",
            Regex("до\\s*01\\s*:?") to "01:00",
            Regex("до\\s*23\\s*:?") to "23:00",
            Regex("^22(:00)?\\s*$") to "22:00",
            Regex("^00(:00)?\\s*$") to "00:00",
            Regex("^01(:00)?\\s*$") to "01:00",
            Regex("^23(:00)?\\s*$") to "23:00"
        )

        for (rawLine in lines) {
            var line = rawLine.trim().replace(Regex("[\\p{So}\\p{Cn}\\p{Cs}\\p{Sk}]+"), "").trim()
            if (line.isEmpty()) continue

            if (normalize(line) == "замена" && lastAddedPersonIndex != null) {
                awaitingReplacementAddress = true
                continue
            }
            val replacement = Regex("(?i)^(?:замена\\s+на|замена|меняется\\s+на|меняться\\s+на|менялась\\s+на|менялся\\s+на|меняются\\s+на|поменялся\\s+на|поменялась\\s+на|заменили\\s+на|заменили|поменяли\\s+на|перевели\\s+на|перенос\\s+на|перенесли\\s+на|перекинули\\s+на|теперь\\s+на|будет\\s+на)\\s*[:\\-]?\\s*(.+)$").find(line)
            if ((replacement != null || awaitingReplacementAddress) && lastAddedPersonIndex != null) {
                val idx = lastAddedPersonIndex!!
                val newAddress = (replacement?.groupValues?.get(1) ?: line).trim().replace(Regex("(?i)\\s*\\(\\d+\\)\\s*$"), "")
                awaitingReplacementAddress = false
                if (idx in people.indices && newAddress.isNotBlank()) {
                    people[idx].address = newAddress
                    val canonicalReplacement = if (normalize(newAddress) == "1935") "Бар 1935" else newAddress
                    people[idx].address = canonicalReplacement
                    people[idx].district = findDistrict(canonicalReplacement)
                        ?: employeeStore?.findDistrictByKnown(people[idx].name, canonicalReplacement)
                    people[idx].raw = people[idx].raw + " [замена: $newAddress]"
                }
                continue
            }
            val inlineReplacement = Regex("(?i)^(.+?)\\s+(?:меняется\\s+на|меняться\\s+на|менялась\\s+на|менялся\\s+на|меняются\\s+на|заменяется\\s+на|замена\\s+на|заменили\\s+на|поменяли\\s+на|перевели\\s+на|перенесли\\s+на|перекинули\\s+на|переезжает\\s+на|теперь\\s+на|будет\\s+на)\\s+(.+)$").find(line)
            if (inlineReplacement != null) {
                val oldAddress = inlineReplacement.groupValues[1].trim()
                val newAddress = inlineReplacement.groupValues[2].trim()
                val oldKey = canonicalAddressKey(oldAddress)
                val matching = people.filter { canonicalAddressKey(it.address) == oldKey }
                if (matching.isEmpty()) continue
                matching.forEach { person ->
                    person.address = capitalizeFirstLetter(newAddress)
                    person.district = findDistrict(newAddress)
                        ?: employeeStore?.findDistrictByKnown(person.name, newAddress)
                        ?: person.district
                    person.raw = person.raw + " [замена: $newAddress]"
                }
                continue
            }

            val normLine = normalize(line)

            if (line.matches(Regex("^\\d+\\s*(?:т|эт|этаж)\\s*:?\\s*$", RegexOption.IGNORE_CASE))) {
                pendingPersonName = null
                currentSenderPersonIds.clear()
                continue
            }
            if (normalize(line).trim(':', '.', '!', ' ') in setOf("иглу", "iglu")) {
                pendingPersonName = null
                continue
            }

            if (normLine.matches(Regex("^(до\\s*)?\\d{1,2}(:\\d{2})?\\s*:?\\s*$"))) {
                for ((pat, tval) in timePatterns) {
                    if (pat.containsMatchIn(normLine)) {
                        currentTime = tval
                        break
                    }
                }
                continue
            }

            val roleHeadingLine = normLine.replace(
                Regex("^(добрый день|доброго дня|доброе утро|добрый вечер|здравствуйте|здравствуй|привет)[\\s.,!?:;-]*"),
                ""
            ).trim()
            var roleFound: String? = null
            for ((key, role) in sectionKeywords) {
                val keyPos = roleHeadingLine.indexOf(key)
                val isHeading = keyPos in 0..8 &&
                    (roleHeadingLine.length < 45 || roleHeadingLine.substring(0, keyPos).trim().isEmpty())
                if (isHeading) {
                    roleFound = role
                    break
                }
            }
            if (roleFound != null) {
                currentRole = roleFound
                pendingPersonName = null
                currentSenderPersonIds.clear()
                var line2 = line.replace(
                    Regex("(?:клининг|развоз|раннер|ранеры|караоке|доставка|кухня|хостес|хостушки|хосты|хост|милашки|офики|официанты|официант|офницы|офники|офисы|офис|вип|барменчики|бармен|бар|менеджеры|менеджер|мен)\\s*:?\\s*", RegexOption.IGNORE_CASE),
                    " "
                )
                line2 = line2.replace(Regex("\\s+"), " ").trim()
                line2 = line2.replace(
                    Regex("(?i)^(?:добрый день|доброго дня|доброе утро|добрый вечер|здравствуйте|здравствуй|привет)[\\s.,!?:;-]*"),
                    ""
                ).trim()
                line2 = line2.replace(Regex("^[А-Яа-яA-Za-zЁё][А-Яа-яA-Za-zЁё0-9_.]*\\s*:\\s*"), "").trim()
                val looksLikePeople = line2.any { it.isDigit() } ||
                    AddressData.STREET_HINTS.any { it.length > 3 && it in normalize(line2) }
                if (!looksLikePeople) {
                    val m = Regex("^(?:до|д)[\\s.]*(\\d{1,2})", RegexOption.IGNORE_CASE).find(line2)
                    if (m != null) {
                        currentTime = hourToSlot(m.groupValues[1].toIntOrNull() ?: -1) ?: currentTime
                    } else {
                        currentTime = extractInlineTime(line2)
                    }
                    line2 = line2.replace(Regex("^(?:до|д)[\\s.]*\\d{1,2}\\s*", RegexOption.IGNORE_CASE), "").trim()
                }
                line2 = line2.replace(Regex("^[.\\s]+"), "").trim()
                if (line2.isEmpty() || line2.length < 3) continue
                line = line2
            }
            val standaloneName = line.trim().removeSuffix(":").trim()
            if (!line.contains(":") && !line.any { it.isDigit() } &&
                AddressData.STREET_HINTS.none { it in normalize(line) } &&
                standaloneName.matches(Regex("^[А-Яа-яЁёA-Za-z]{2,18}$")) &&
                normalize(standaloneName) !in sectionKeywords.keys &&
                normalize(standaloneName) !in setOf("своим", "своими", "свои", "свой", "своя", "свое", "своё", "сам", "сама", "иглу", "iglu")
            ) {
                pendingPersonName = standaloneName
                continue
            }

            if (line.matches(Regex("^[A-Za-z][A-Za-z0-9_.]*\\s*:.*")) &&
                sectionKeywords.keys.none { it in normalize(line) }
            ) {
                currentRole = null
                val after = line.replace(Regex("^[A-Za-z][A-Za-z0-9_.]*\\s*:\\s*"), "").trim()
                if (after.isNotEmpty() && after.length > 3) {
                    line = after
                } else continue
            }

            if (line.endsWith(":") && line.length < 60 &&
                !normalize(line).matches(Regex("^до\\s*\\d{1,2}(:\\d{2})?$"))
            ) {
                val heading = line.removeSuffix(":").trim()
                val headingNorm = normalize(heading)
                if (headingNorm !in sectionKeywords.keys && !heading.any { it.isDigit() }) {
                    currentSenderPersonIds.clear()
                }
                pendingPersonName = null
                currentRole = null
                awaitingReplacementAddress = false
                continue
            }
            if (line.matches(Regex("^(\\d+\\s*(т|эт|этаж|терраса)|ранер|ранеры|клининг|развоз|кухня|хостес|хостушки|хосты|хост|милашки|барменчики|бармен|бар|караоке|доставка|офики|вип|менеджеры|менеджер|мен)\\s*:?\\s*$", RegexOption.IGNORE_CASE)) ||
                normalize(line).let { n ->
                    n in listOf("хост", "хосты", "хостес", "хостушки", "милашки") ||
                        (n.contains("хост") && n.length < 40 && !n.any { it.isDigit() })
                }
            ) {
                val n = normalize(line)
                pendingPersonName = null
                currentSenderPersonIds.clear()
                currentRole = when {
                    "ран" in n -> "офф-ран"
                    "клининг" in n -> "клин"
                    "кухн" in n -> "кух"
                    "хост" in n || "милаш" in n -> "хост"
                    "офниц" in n || "офник" in n || "официант" in n || "офик" in n || "офис" in n || "хинкал" in n -> "офф"
                    "бар" in n -> "бар"
                    "караоке" in n -> "кар"
                    "доставк" in n -> "дост"
                    "менедж" in n || "мен" in n -> "мен"
                    else -> null
                }
                continue
            }
            run {
                val mRole = Regex(
                    """(?i)^(?:[А-Яа-яЁёA-Za-z][А-Яа-яЁёA-Za-z0-9_.]*)\s*:\s*(клининг|развоз|раннер|ранеры|караоке|доставка|кухня|хостес|хостушки|хосты|хост|милашки|офики|официанты|официант|офницы|офники|офисы|офис|вип|бар|менеджеры|менеджер|мен)\s*$"""
                ).find(line.trim())
                if (mRole != null) {
                    val rk = mRole.groupValues[1].lowercase().replace('ё', 'е')
                    currentRole = when {
                        "ран" in rk -> "офф-ран"
                        "клининг" in rk -> "клин"
                        "кухн" in rk -> "кух"
                        "хост" in rk -> "хост"
                        "офниц" in rk || "офник" in rk || "официант" in rk || "офик" in rk || "офис" in rk || "хинкал" in rk -> "офф"
                        "бар" in rk -> "бар"
                        "караоке" in rk || rk == "кар" -> "кар"
                        "доставк" in rk -> "дост"
                        "менедж" in rk || "мен" in rk -> "мен"
                        else -> null
                    }
                    line = ""
                }
            }
            if (line.isEmpty()) continue
            if (normalize(line).matches(Regex("^(до\\s*)?\\d{1,2}(:\\d{2})?\\s*$"))) continue
            if (line.length < 4) continue

            val leadingInlineTime = extractInlineTime(line)
            if (leadingInlineTime != null) {
                currentTime = leadingInlineTime
                val withoutTime = line.replace(Regex("(?i)\\s*до\\s*\\d{1,2}(:\\d{2})?\\s*:?\\s*$"), "").trim()
                if (withoutTime.isNotBlank() && !withoutTime.any { it.isDigit() } &&
                    AddressData.STREET_HINTS.none { it in normalize(withoutTime) }) {
                    val nameKey = normalize(withoutTime)
                    people.filter {
                        val existingName = normalize(it.name)
                        existingName.isNotBlank() && (existingName == nameKey || existingName.startsWith(nameKey) || nameKey.startsWith(existingName))
                    }.forEach { it.timeGroup = leadingInlineTime }
                    continue
                }
            }
            line = line.replace(Regex("^до\\s*\\d{1,2}\\s*:?\\s*", RegexOption.IGNORE_CASE), "").trim()
            line = line.replace(Regex("^[:;,.]+\\s*"), "").trim()
            if (line.isEmpty()) continue

            val timeMarks = Regex("(?i)до\\s*\\d{1,2}").findAll(line).count()
            val timedChunks = if (timeMarks >= 2 || (timeMarks == 1 && line.length > 28)) {
                splitLineByTimes(line)
            } else {
                listOf(line to null)
            }

            val candidates = mutableListOf<Triple<String?, String, String>>()
            val chunkTimes = mutableMapOf<String, String?>()

            for ((chunk, chunkTime) in timedChunks) {
                val subLines = mutableListOf<String>()
                if (chunk.length > 35 && chunk.count { it.isDigit() } >= 2) {
                    val rawParts = chunk.split(Regex("(?<=\\d)\\s+(?=[А-Яа-яЁёA-Za-z][А-Яа-яЁёA-Za-z0-9_.]{1,20}\\s*[-–—])"))
                    val parts = mutableListOf<String>()
                    for (part in rawParts) {
                        val pp = part.trim()
                        if (pp.length < 3) {
                            if (parts.isNotEmpty()) parts[parts.lastIndex] = parts.last() + " " + pp
                            continue
                        }
                        parts.add(pp)
                    }
                    if (parts.isEmpty()) subLines.add(chunk) else subLines.addAll(parts)
                } else {
                    val conjunctionParts = chunk.split(Regex("\\s+и\\s+", RegexOption.IGNORE_CASE))
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    val hasOwnMarker = listOf("своим", "своими", "свои", "свой", "своя", "свое", "своё", "сама", "сам", "самостоятельно", "не едет", "не везти", "не забирать", "не нужен водитель")
                        .any { it in normalize(chunk) }
                    if (conjunctionParts.size >= 2 && conjunctionParts.all { part -> part.any(Char::isDigit) }) {
                        subLines.addAll(conjunctionParts.map { part ->
                            if (hasOwnMarker && listOf("своим", "своими", "свои", "свой", "своя", "свое", "своё", "сама", "сам", "самостоятельно", "не едет", "не везти", "не забирать", "не нужен водитель")
                                    .none { it in normalize(part) }) "$part своим" else part
                        })
                    } else {
                        subLines.add(chunk)
                    }
                }
                for (pp0 in subLines) {
                    val pp = pp0.trim()
                    if (pp.isEmpty() || normalize(pp).matches(Regex("^(до\\s*\\d+|22|00|01|23)$"))) continue
                    var (n, a) = parsePersonLine(pp)
                    if (a != null && n != null) {
                        val nNorm = normalize(n)
                        val aNorm = normalize(a)
                        when {
                            nNorm.endsWith(" солнечный") && aNorm.matches(Regex("\\d+[а-яa-z]?")) -> {
                                n = n.substringBeforeLast(" ").trim(); a = "Солнечный $a"
                            }
                            nNorm.endsWith(" максима") && aNorm.startsWith("горького") -> {
                                n = n.substringBeforeLast(" ").trim(); a = "Максима $a"
                            }
                            nNorm.endsWith(" лен") && aNorm.startsWith("кома") -> {
                                n = n.substringBeforeLast(" ").trim(); a = "Ленинского комсомола " + a.replace(Regex("(?i)^кома\\s*"), "")
                            }
                            nNorm.endsWith(" б х") && aNorm.matches(Regex("\\d+[а-яa-z]?")) -> {
                                n = n.substringBeforeLast(" ").trim().substringBeforeLast(" ").trim(); a = "БХ $a"
                            }
                        }
                    }
                    if (a != null && a.length > 1) {
                        val twoNames = n?.trim()?.split(Regex("\\s+"))
                        val knownGivenNames = setOf("миша", "михаил", "настя", "анастасия", "даша", "дарья", "дима", "дмитрий", "оля", "ольга", "вика", "виктория", "соня", "софия", "аня", "анна", "лиза", "елизавета", "маша", "мария", "катя", "екатерина", "валя", "валерия", "глеб", "лиа", "лия")
                        if (twoNames?.size == 2 && twoNames.all { normalize(it) in knownGivenNames }) {
                            twoNames.forEach { candidates.add(Triple(it, a, pp)) }
                        } else candidates.add(Triple(n, a, pp))
                        if (chunkTime != null) chunkTimes[pp] = chunkTime
                    }
                }
            }

            for ((parsedName, address, rawP) in candidates) {
                val pendingName = pendingPersonName
                pendingPersonName = null
                val name = parsedName ?: employeeStore?.findNameByKnown(address) ?: pendingName
                if (address.isBlank()) continue
                val addrNorm = normalize(address)
                if (addrNorm.length < 2) continue
                if (addrNorm.matches(Regex("^(до\\s*)?\\d{1,2}(:\\d{2})?$"))) continue
                if (addrNorm in listOf("клининг", "развоз", "кухня", "хостес", "хостушки", "хосты", "хост", "милашки", "бар", "караоке", "доставка", "ранеры", "ранер", "офики", "вип", "барменчики", "бармен", "менеджеры", "менеджер", "мен", "терраса", "этаж")) continue
                if (listOf("добрый вечер", "добрый день", "привет", "здравствуй", "как дела").any { it in addrNorm }) continue
                if (listOf("добрый вечер", "добрый день", "привет").any { it in normalize(rawP) }) continue

                val hasDigit = address.any { it.isDigit() }
                val hasStreet = AddressData.STREET_HINTS.any { it in addrNorm } || AddressData.SYNONYMS.keys.any { it in addrNorm }
                val markedOwnRide = listOf("своим", "своими", "свои", "свой", "своя", "свое", "своё", "сама", "сам", "самостоятельно", "не едет", "не везти", "не забирать", "не нужен водитель").any { it in normalize(rawP) }
                if (!hasDigit && !hasStreet && addrNorm !in ADDRESS_INDEX && addrNorm.length < 8 && !markedOwnRide) continue

                val inlineT = chunkTimes[rawP] ?: extractInlineTime(rawP) ?: extractInlineTime(address)
                var addressForParse = address
                addressForParse = addressForParse.replace(Regex("(?i)\\s*до\\s*\\d{1,2}\\s*$"), "").trim()
                val rawTime = when {
                    inlineT != null -> inlineT
                    currentRole == "дост" && currentTime == null -> getDeliveryDefaultTime()
                    else -> currentTime ?: mainTime
                }
                val timeGroup = clampSlotToAllowed(rawTime, slotMode)

                var addressClean = addressForParse.ifBlank { address }
                addressClean = addressClean.replace("мир всем", "проспект мира", ignoreCase = true)
                addressClean = addressClean.replace(Regex("(?iu)\\b324\\s*стр(?:ел(?:ков(?:ая|ой)?|к)?|)\\s*дивизи(?:и|я)\\s*(\\d+[а-яa-z]?)\\b"), "324 стрелковая дивизия $1")
                addressClean = addressClean.replace(Regex("(?iu)\\b(324)\\s*стр\\s*(\\d+)"), "$1 стрелковая дивизия $2")
                addressClean = addressClean.replace(Regex("(?i)\\b(9)\\s*пят\\.?\\s*(\\d+)"), "$1 пятилетки $2")
                addressClean = addressClean.replace(Regex("\\d+\\s*чел\\.?\\s*", RegexOption.IGNORE_CASE), "")
                addressClean = addressClean.replace(Regex("(?iu)(?<!\\p{L})гражд(?:ан)?\\.?(?=\\s|\\d|$)"), "гражданская")
                addressClean = addressClean.replace(Regex("\\bлубумб[аыу]?\\b", RegexOption.IGNORE_CASE), "лумумбы")
                addressClean = addressClean.replace(Regex("\\b50-лет\\b", RegexOption.IGNORE_CASE), "50 лет октября")
                addressClean = addressClean.replace(Regex("(?i)\\b50\\s*лет\\s+(\\d+[а-яa-z]?)\\b"), "50 лет октября $1")
                addressClean = addressClean.replace(Regex("(?iu)\\b500\\s*-?\\s*лет(?:ия|ит|и)?\\s+чебоксар\\s*(\\d+[а-яa-z]?)\\b"), "500-летия Чебоксар $1")
                addressClean = addressClean.replace(Regex("\\bстрелковач\\b", RegexOption.IGNORE_CASE), "стрелковая")
                addressClean = addressClean.replace(Regex("\\bгостело\\b", RegexOption.IGNORE_CASE), "гастелло")
                addressClean = addressClean.replace(Regex("(?iu)лен\\s*кома"), "ленинского комсомола")
                addressClean = addressClean.replace(Regex("(?iu)\\bкома\\s*(\\d+)"), "ленинского комсомола $1")
                addressClean = addressClean.replace(Regex("(?iu)\\bкома(\\d+)"), "ленинского комсомола $1")
                addressClean = addressClean.replace(
                    Regex("(?iu)^\\s*(?:трктор|трактор|тракт|прт)\\.?\\s+(\\d.*)$"),
                    "тракторостроителей $1"
                )
                addressClean = addressClean.replace(Regex("(?iu)\\bтрктор\\b"), "тракторостроителей")
                addressClean = addressClean.replace(Regex("(?i)\\bтракт\\.?\\b"), "тракторостроителей")
                addressClean = addressClean.replace(Regex("(?iu)\\bтрактор\\b"), "тракторостроителей")
                addressClean = addressClean.replace(Regex("(?iu)\\bпрт\\.?\\b"), "тракторостроителей")
                addressClean = addressClean.replace(Regex("(?i)\\bунивер\\b"), "университетская")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*университет\\s+(\\d.*)$"), "университетская $1")
                addressClean = addressClean.replace(Regex("(?iu)\\bмосковкий\\b"), "московский проспект")
                addressClean = addressClean.replace(Regex("(?iu)\\bмосковский\\b(?!\\s*проспект)"), "московский проспект")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*московкий\\s+(\\d.*)$"), "московский проспект $1")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*московский\\s+(?!проспект\\s)(\\d.*)$"), "московский проспект $1")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*горького\\s+(\\d.*)$"), "максима горького $1")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*м\\.?\\s*горького\\s+(\\d.*)$"), "максима горького $1")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*эгерский\\s+(\\d.*)$"), "эгерский бульвар $1")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*сапожник\\s+(\\d.*)$"), "сапожникова $1")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*(?:проспект\\s+)?(?:геннадия\\s+)?айги\\s+(\\d.*)$"), "проспект геннадия айги $1")
                addressClean = addressClean.replace("обиковмкая", "обиковская", ignoreCase = true)
                addressClean = addressClean.replace(Regex("(?iu)^\\s*обиково\\s*40\\s*б?\\s*$"), "обиковская 40")
                addressClean = addressClean.replace(Regex("(?iu)^нат\\.?\\s*(обиковская\\s+\\d.*)$"), "$1")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*9\\s*й\\s*пятилетки\\s+(\\d.*)$"), "9 пятилетки $1")
                addressClean = addressClean.replace(Regex("(?i)\\bмишаня\\b"), "михайлова")
                addressClean = addressClean.replace(Regex("(?i)спиридон\\s+мишаня"), "спиридона михайлова")
                addressClean = addressClean.replace(Regex("(?i)\\bтукташ[аыу]?\\b"), "тукташа")
                addressClean = addressClean.replace(Regex("(?i)\\bболгарстроя\\b"), "болгарстроя")
                addressClean = addressClean.replace(Regex("(?i)деловой\\s*центр\\s*республики"), "деловой центр республики")
                addressClean = addressClean.replace(Regex("(?i)(\\d+)\\s*к\\s*(\\d+)"), "$1к$2")
                addressClean = addressClean.replace(Regex("(?i)(\\d+)\\s*,?\\s*корпус\\s*(\\d+)"), "$1к$2")
                addressClean = addressClean.replace(Regex("(?i)\\bкорпус\\s*(\\d+)"), "к$1")
                addressClean = addressClean.replace(Regex("(?i)\\bстаж[её]рка\\b|\\bинститут образования\\b"), "институт образования")
                addressClean = addressClean.replace(Regex("(?i)\\bстартовая\\s*(3\\s*(?:к\\s*1|/\\s*1))\\b"), "стартовая 3к1")
                addressClean = addressClean.replace(Regex("(?i)\\bб\\s*зел[её]ный\\s*1\\s*а\\b"), "бульвар зеленый 1а")
                addressClean = addressClean.replace(Regex("(?i)\\bлен\\s*кома\\s*44\\b|\\bкома\\s*44\\b"), "ленинского комсомола 44")
                addressClean = addressClean.replace(Regex("(?i)\\b9\\s*пят\\.?\\s*15\\b"), "9 пятилетки 15")
                addressClean = addressClean.replace(Regex("(?iu)обиковская\\s*40\\s*б(?=\\s|$|[,;])"), "обиковская 40б")
                addressClean = addressClean.replace(Regex("(?i)\\bасламаса\\s*11\\b"), "асламаса 11")
                addressClean = addressClean.replace(Regex("(?i)\\bсолнечный\\s*бульвар?\\s*18\\b"), "солнечный 18")
                addressClean = addressClean.replace(Regex("(?i)\\bбажова\\s*5\\s*а\\b"), "бажова 5а")
                addressClean = addressClean.replace(Regex("(?i)\\bниколаева\\s*16\\b"), "николаева 16")
                addressClean = addressClean.replace(Regex("(?i)\\bвороб[её]вых?\\s*20\\b"), "воробьевых 20")
                addressClean = addressClean.replace(Regex("(?i)\\bкупца\\s*ефремова\\s*3\\b"), "бульвар купца ефремова 3")
                addressClean = addressClean.replace(Regex("(?i)\\bбульвар\\s*юности\\b"), "бульвар юности")
                addressClean = addressClean.replace(Regex("(?i)\\bмаксима\\s+горького\\s*31\\b"), "максима горького 31")
                addressClean = Regex("(?iu)(?<!\\p{L})б\\.?\\s*х\\.?\\s*(\\d+)(?:\\s*к\\s*(\\d+))?\\b").replace(addressClean) { match ->
                    "богдана хмельницкого ${match.groupValues[1]}" +
                        match.groupValues[2].takeIf { it.isNotBlank() }?.let { "к$it" }.orEmpty()
                }
                addressClean = addressClean.replace(Regex("(?i)\\bволжский\\b"), "волжский")
                addressClean = addressClean.replace(Regex("(?i)\\bтаможня\\b"), "таможня")
                addressClean = addressClean.replace(Regex("(?i)\\bколян\\s*16\\b"), "николаева 16")
                addressClean = addressClean.replace(Regex("(?i)\\bлунис\\s*б\\s*х\\s*111\\b"), "бх 111")
                addressClean = addressClean.replace(Regex("(?i)\\bмаксим\\s+горького\\s*31\\b"), "максима горького 31")
                addressClean = addressClean.replace(Regex("(?i)\\bбульвар\\s+купца\\s+ефремова\\s+3\\b"), "бульвар купца ефремова 3")
                addressClean = addressClean.replace(Regex("(?i)\\bпятилетки\\s*15\\b"), "9 пятилетки 15")
                addressClean = addressClean.replace(Regex("(?i)\\bпирогова\\s*20\\b"), "пирогова 20")
                if (normalize(addressClean) == "1935") addressClean = "Бар 1935"
                addressClean = addressClean.replace(Regex("(?i)\\bэнгельса\\s*18\\s*\\((\\d+)\\)"), "энгельса 18")
                addressClean = addressClean.replace(Regex("(?i)\\s*\\(\\d+\\)\\s*$"), "")
                addressClean = addressClean.replace(Regex("(?i)\\bпиорер\\b"), "пионерская")
                addressClean = addressClean.replace(Regex("(?i)\\bпионер\\b(?!ская)"), "пионерская")
                addressClean = addressClean.replace(Regex("(?i)\\bкрутова\\b"), "жени крутовой")
                addressClean = addressClean.replace(Regex("(?i)\\bкрутовой\\b"), "жени крутовой")
                addressClean = addressClean.replace(Regex("(?i)\\bмитова\\b"), "миттова")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*ост\\.?\\s*миттова\\s*$"), "остановка миттова")
                addressClean = addressClean.replace(Regex("(?iu)^\\s*ост\\.?\\s*деловой\\s*центр\\s*республики\\s*$"), "остановка деловой центр республики")
                addressClean = addressClean.replace(Regex("(?i)9\\s*пят\\.?\\s*15"), "9 пятилетки 15")
                addressClean = addressClean.replace(Regex("(?i)9й?\\s*пятилетки\\s*15"), "9 пятилетки 15")
                addressClean = addressClean.replace(Regex("(?i)проспект\\s*9[-й]*\\s*пятилетки\\s*15"), "9 пятилетки 15")
                addressClean = addressClean.replace(Regex("(?i)грасиса\\s*6\\s*к\\s*2"), "грасиса 6к2")
                addressClean = addressClean.replace(Regex("(?i)грасиса\\s*6к\\s*2"), "грасиса 6к2")
                addressClean = addressClean.replace(Regex("(?i)коллективная\\s*2"), "коллективная 2")
                addressClean = addressClean.replace(Regex("(?i)рождественнского"), "рождественского")
                addressClean = addressClean.replace(Regex("(?i)\\bб\\.?\\s*зелён?ый\\b"), "бульвар зеленый")
                addressClean = addressClean.replace(Regex("(?i)бульвар\\s+зелён?ый"), "бульвар зеленый")
                addressClean = addressClean.replace(Regex("(?iu)(\\d+)\\s+а(?=\\s|$|[,;])"), "$1а")
                addressClean = addressClean.replace(Regex("(?iu)(\\d+)\\s+б(?=\\s|$|[,;])"), "$1б")
                addressClean = addressClean.replace(Regex("(?i)\\b(\\d+)\\s*/\\s*(\\d+)\\b"), "$1к$2")
                addressClean = addressClean.replace(Regex("([А-Яа-яЁёA-Za-z])(\\d)"), "$1 $2")
                addressClean = addressClean.replace(Regex("(?i)(\\d+)\\s*к\\s*(\\d+)"), "$1к$2")
                when {
                    normalize(addressClean).startsWith("б зеленый") -> addressClean = "бульвар зеленый 1а"
                    normalize(addressClean).startsWith("колян 16") -> addressClean = "николаева 16"
                    normalize(addressClean).startsWith("лунис б х") -> addressClean = "бх 111"
                    normalize(addressClean) == "1935" -> addressClean = "Бар 1935"
                }
                addressClean = addressClean.replace(Regex("[\\p{So}\\p{Cn}\\p{Cs}\\p{Sk}]+"), "") 
                addressClean = addressClean.replace(Regex("чебоксары[,\\s]*", RegexOption.IGNORE_CASE), "").trim()
                if (normalize(addressClean).startsWith("кугеси ")) {
                    val firstSpace = addressClean.indexOf(' ')
                    if (firstSpace >= 0) addressClean = addressClean.substring(firstSpace + 1).trim()
                }
                addressClean = addressClean.replace(Regex("(?i)^кугеси\\s+"), "").trim()
                addressClean = addressClean.replace(Regex("\\s*\\([^)]*(?:чел|своим|факт|скорее)[^)]*\\)?\\s*", RegexOption.IGNORE_CASE), " ").trim()
                addressClean = addressClean.replace(Regex("(?i)(?<![\\p{L}\\p{N}])[xх]\\s*\\d+\\b"), " ").trim()
                val pureDistrict = when (normalize(addressClean)) {
                    "нчк", "новичк", "нович" -> "НЧК"
                    "богданка" -> "БОГДАНКА"
                    "кугеси" -> "КУГЕСИ"
                    "сзр" -> "СЗР"
                    "юзр" -> "ЮЗР"
                    "нюр" -> "НЮР"
                    "центр" -> "ЦЕНТР"
                    "новый" -> "НОВЫЙ"
                    else -> null
                }
                if (pureDistrict == null) {
                    addressClean = addressClean.replace(
                        Regex("(?i)\\s*\\b(кугеси|сзр|юзр|нюр|нчк|центр|новый|богданка)\\b\\s*$"),
                        ""
                    ).trim()
                }
                val isOwnRide = listOf("своим", "своими", "свои", "свой", "своя", "свое", "своё", "сама", "сам", "самостоятельно", "не едет", "не везти", "не забирать", "не нужен водитель").any {
                    it in normalize(rawP) || it in normalize(addressClean)
                }
                for (ownMarker in listOf("своими", "своим", "свои", "свой", "своя", "свое", "своё", "сама", "сам", "самостоятельно", "не едет", "не везти", "не забирать", "не нужен водитель")) {
                    addressClean = addressClean.replace(ownMarker, "", ignoreCase = true)
                }
                addressClean = addressClean.replace(Regex("\\s+"), " ").trim(' ', '.', '-', ':')
                if (addressClean.isBlank() && isOwnRide) addressClean = "Своим"

                var district = pureDistrict ?: findDistrict(addressClean)
                if (district == null && listOf("богдан", "б.х", "бх").any { it in normalize(addressClean) }) {
                    district = "БОГДАНКА"
                }
                if (district == null) {
                    val rawNorm = normalize("$rawP $address")
                    district = when {
                        "кугеси" in rawNorm -> "КУГЕСИ"
                        "винокуров" in rawNorm -> "НЧК"
                        "крутов" in rawNorm -> "НЧК"
                        "пионер" in rawNorm || "пиорер" in rawNorm -> "НЧК"
                        rawNorm == "нчк" || "новичк" in rawNorm || Regex("\\bнович\\b").containsMatchIn(rawNorm) -> "НЧК"
                        "дементьев" in rawNorm -> "БОГДАНКА"
                        "токарев" in rawNorm -> "НОВЫЙ"
                        "рождественск" in rawNorm -> "ЦЕНТР"
                        Regex("мит+ов").containsMatchIn(rawNorm) -> "ЮЗР"
                        "текстильщик" in rawNorm -> "ЦЕНТР"
                        "маршак" in rawNorm -> "ЦЕНТР"
                        (("зелен" in rawNorm || "зелён" in rawNorm) &&
                            ("бульвар" in rawNorm || "б." in rawNorm || Regex("\\d").containsMatchIn(rawNorm))) -> "НЧК"
                        "обиков" in rawNorm -> "НЮР"
                        listOf("трактор", "трктор", "тракт", "прт", "тракторостроител").any { it in rawNorm } -> "НЮР"
                        "болгар" in rawNorm || "пролетар" in rawNorm -> "НЮР"
                        "универ" in rawNorm || "московк" in rawNorm -> "СЗР"
                        "спиридон" in rawNorm || "мишаня" in rawNorm || "михайлов" in rawNorm -> "СЗР"
                        "тукташ" in rawNorm || "ривер" in rawNorm || "деловой" in rawNorm -> "ЦЕНТР"
                        "граждан" in rawNorm || "гражд" in rawNorm -> "ЮЗР"
                        "коллективн" in rawNorm -> "ЮЗР"
                        "грасис" in rawNorm -> "ЮЗР"
                        Regex("(?iu)9\\s*пятилетк(?:а|и)\\s+\\d").containsMatchIn(addressClean) -> "НЮР"
                        else -> null
                    }
                }
                if (district == null && addressClean.any { it.isDigit() }) {
                    district = employeeStore?.findDistrictByKnown(name, addressClean)
                        ?: employeeStore?.findDistrictByKnown(name, address)
                }

                if (isOwnRide) {
                    val ownAddress = if (!name.isNullOrBlank() &&
                        normalize(addressClean).matches(Regex("\\d+[а-яa-z]?"))) {
                        "$name $addressClean"
                    } else addressClean
                    val ownKey = canonicalAddressKey(ownAddress)
                    if (ownKey.isNotBlank() && ownKey != "своим") {
                        pendingOwnAddressKeys.add(ownKey)
                        people.filter { canonicalAddressKey(it.address) == ownKey }
                            .forEach { it.isDelivered = true }
                    }
                    if (!name.isNullOrBlank()) {
                        people.filter { normalize(it.name) == normalize(name) }
                            .forEach { it.isDelivered = true }
                    }
                    if (normalize(addressClean) in setOf("своим", "своими", "свои", "свой", "своя", "свое", "своё")) {
                        people.filter { it.id in currentSenderPersonIds }.forEach { it.isDelivered = true }
                        if (currentSenderPersonIds.isEmpty() && lastAddedPersonIndex != null) {
                            people.getOrNull(lastAddedPersonIndex!!)?.isDelivered = true
                        }
                    }
                    continue
                }

                var nPeople = Regex("\\((\\d+)\\)\\s*$").find(rawP)?.groupValues?.get(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val mN = Regex("(\\d+)\\s*чел\\.?", RegexOption.IGNORE_CASE).find(normalize(rawP))
                    ?: Regex("(\\d+)\\s*чел\\.?", RegexOption.IGNORE_CASE).find(normalize(address))
                if (mN != null) {
                    nPeople = max(1, mN.groupValues[1].toIntOrNull() ?: 1)
                } else {
                    val mX = Regex("(?i)(?:^|\\s)[xх]\\s*(\\d+)\\b").find(normalize(rawP))
                        ?: Regex("(?i)(?:^|\\s)[xх]\\s*(\\d+)\\b").find(normalize(address))
                    if (mX != null) {
                        nPeople = max(1, mX.groupValues[1].toIntOrNull() ?: 1)
                    }
                }

                val nameList = if (!name.isNullOrBlank() && ("," in name || " и " in name.lowercase())) {
                    name.split(Regex("\\s*,\\s*|\\s+и\\s+", RegexOption.IGNORE_CASE))
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                } else {
                    listOf(name)
                }
                val copies = max(nPeople, nameList.size)
                for (i in 0 until copies) {
                    val nm = when {
                        nameList.size > 1 -> nameList.getOrNull(i)
                        nPeople > 1 && name == null -> null
                        else -> name
                    }
                    val createdPersonId = UUID.randomUUID().toString()
                    people.add(
                        Person(
                            id = createdPersonId,
                            name = nm?.let(::capitalizeFirstLetter),
                            address = capitalizeFirstLetter(addressClean.ifBlank { address }),
                            district = district,
                            role = currentRole ?: employeeStore?.findRoleByKnown(nm, addressClean) ?: managerRoleForName(nm),
                            timeGroup = timeGroup,
                            raw = if (i == 0) rawP else "$rawP #${i + 1}",
                            isDelivered = isOwnRide,
                            orderIndex = people.size
                        )
                    )
                    lastAddedPersonIndex = people.lastIndex
                    currentSenderPersonIds.add(createdPersonId)
                }
            }
            if (timedChunks.any { it.second != null }) {
                currentTime = null
            }
        }
        if (pendingOwnAddressKeys.isNotEmpty()) {
            people.filter { canonicalAddressKey(it.address) in pendingOwnAddressKeys }
                .forEach { it.isDelivered = true }
        }
        return people
    }

    fun initializeOrderIndices(people: List<Person>): List<Person> {
        fun compareAlphabetically(a: Person, b: Person): Int {
            val collator = java.text.Collator.getInstance(java.util.Locale("ru")).apply {
                strength = java.text.Collator.PRIMARY
            }
            fun addressKey(address: String): Pair<Int, String> {
                val value = address.trim().replace('ё', 'е')
                return if (value.firstOrNull()?.isDigit() == true) 1 to value else 0 to value
            }
            val ka = addressKey(a.address)
            val kb = addressKey(b.address)
            var c = ka.first.compareTo(kb.first)
            if (c == 0) {
                if (ka.first == 1) {
                    val ma = Regex("^(\\d+)(.*)$").find(ka.second)
                    val mb = Regex("^(\\d+)(.*)$").find(kb.second)
                    if (ma != null && mb != null) {
                        c = (ma.groupValues[1].toBigIntegerOrNull() ?: java.math.BigInteger.ZERO)
                            .compareTo(mb.groupValues[1].toBigIntegerOrNull() ?: java.math.BigInteger.ZERO)
                        if (c == 0) c = collator.compare(ma.groupValues[2], mb.groupValues[2])
                    } else c = collator.compare(ka.second, kb.second)
                } else c = collator.compare(ka.second, kb.second)
            }
            if (c == 0) c = collator.compare(a.name ?: "", b.name ?: "")
            if (c == 0) c = a.orderIndex.compareTo(b.orderIndex)
            return c
        }

        return people.groupBy { it.district to it.timeGroup }
            .values
            .flatMap { group ->
                group.sortedWith(Comparator(::compareAlphabetically)).mapIndexed { index, person ->
                    person.copy(orderIndex = index)
                }
            }
            .sortedBy { it.id }
            .let { ordered ->
                val byId = ordered.associateBy { it.id }
                people.map { byId.getValue(it.id) }
            }
    }

    private fun isReadyForRouting(person: Person): Boolean =
        person.address.isNotBlank() &&
            !person.district.isNullOrBlank() &&
            person.timeGroup in SLOT_ORDER &&
            (person.assignedDriver == null || Driver.entries.any { it.number == person.assignedDriver })

    fun buildStructuredOutput(
        people: List<Person>,
        selectedDriver: Driver,
        slotMode: SlotMode = SlotMode.AUTO
    ): List<TimeSlotGroup> {
        val configured = getTimeSlots(slotMode)
        val fromPeople = people.map { it.timeGroup }.filter { it.isNotBlank() }.distinct()

        val slotOrder = listOf("22:00", "23:00", "00:00", "01:00")

        val slots = (configured + fromPeople)
            .distinct()
            .sortedBy { slot -> slotOrder.indexOf(slot).let { i -> if (i < 0) 100 else i } }
        val byTime = people.groupBy { it.timeGroup }

        val orderDriver1 = listOf("СЗР", "ЮЗР")
        val orderDriver2 = listOf("ЦЕНТР", "НОВЫЙ", "НЧК")
        val orderDriver3 = listOf("НЮР", "КУГЕСИ")
        val bog = "БОГДАНКА"

        fun groupByDistrict(plist: List<Person>): Map<String, List<Person>> {
            return plist.groupBy { it.district ?: "НЕОПР" }
        }

        fun sortPeople(plist: List<Person>): List<Person> = plist.sortedWith(
            compareBy<Person> { it.orderIndex }
                .thenBy { it.id }
        )

        val result = mutableListOf<TimeSlotGroup>()

        for (slot in slots) {
            val slotPeople = byTime[slot] ?: continue
            if (slotPeople.isEmpty()) continue

            val groups = groupByDistrict(slotPeople.filter(::isReadyForRouting))

            val c2 = orderDriver2.sumOf { groups[it]?.size ?: 0 }
            val c3 = orderDriver3.sumOf { groups[it]?.size ?: 0 }
            val bogTo2 = c2 <= c3

            val driverOrder = when (selectedDriver) {
                Driver.ONE -> listOf(Driver.ONE, Driver.TWO, Driver.THREE)
                Driver.TWO -> listOf(Driver.TWO, Driver.ONE, Driver.THREE)
                Driver.THREE -> listOf(Driver.THREE, Driver.ONE, Driver.TWO)
            }

            val driverSections = mutableListOf<DriverSection>()

            val forcedByDriver = slotPeople
                .filter { it.assignedDriver != null && isReadyForRouting(it) }
                .groupBy { it.assignedDriver!! }
            val unassigned = slotPeople.filter {
                it.assignedDriver == null && isReadyForRouting(it)
            }
            val unassignedGroups = groupByDistrict(unassigned)

            for (drv in driverOrder) {
                val districtsForDriver = when (drv) {
                    Driver.ONE -> orderDriver1
                    Driver.TWO -> if (bogTo2) listOf(bog) + orderDriver2 else orderDriver2
                    Driver.THREE -> if (!bogTo2) listOf(bog) + orderDriver3 else orderDriver3
                }

                val districtGroups = mutableListOf<DistrictGroup>()
                var total = 0
                val usedIds = mutableSetOf<String>()

                for (d in districtsForDriver) {
                    val plist = (unassignedGroups[d] ?: emptyList())
                    if (plist.isNotEmpty()) {
                        val sorted = sortPeople(plist)
                        val activeCount = sorted.count { !it.isDelivered }
                        districtGroups.add(DistrictGroup(d, sorted, activeCount))
                        total += activeCount
                        usedIds.addAll(sorted.map { it.id })
                    }
                }

                val forced = forcedByDriver[drv.number] ?: emptyList()
                if (forced.isNotEmpty()) {
                    val byDist = forced.groupBy { it.district?.takeIf { value -> value.isNotBlank() } ?: "НЕОПРЕДЕЛЕНО" }
                    for ((d, plist) in byDist) {
                        val sorted = sortPeople(plist)
                        val existing = districtGroups.indexOfFirst { it.district == d }
                        if (existing >= 0) {
                            val merged = sortPeople(districtGroups[existing].people + sorted)
                            val activeCount = merged.count { !it.isDelivered }
                            districtGroups[existing] = DistrictGroup(d, merged, activeCount)
                            total = districtGroups.sumOf { it.activeCount }
                        } else {
                            val activeCount = sorted.count { !it.isDelivered }
                            districtGroups.add(DistrictGroup(d, sorted, activeCount))
                            total += activeCount
                        }
                    }
                }

                if (districtGroups.isNotEmpty()) {
                    driverSections.add(DriverSection(drv, districtGroups, total))
                }
            }

            if (driverSections.isNotEmpty()) {
                result.add(TimeSlotGroup(slot, driverSections))
            }
        }

        return result
    }

    fun getUndefined(people: List<Person>): List<Person> = people.filterNot(::isReadyForRouting)
}
