package com.smartsentinel.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Turns a device name into phonemes for the hub's voice commands (ESP-SR MultiNet7, English).
 *
 * MultiNet7 takes commands with their phonemes, written in esp-sr's own one-letter alphabet. esp-sr makes
 * them with tool/multinet_g2p.py: the word's ARPAbet pronunciation, then the table below. The hub has no
 * room for esp-sr's on-chip dictionary (595 KB), so the app does the same here with CMUdict
 * (assets/cmudict.dict, Carnegie Mellon University, BSD licence in assets/cmudict-LICENSE.txt).
 *
 * A word not in the dictionary is tried as two dictionary words joined ("soundbox" = sound + box);
 * numbers 0 to 20 are spelt out. If a word still can't be found, the name gets no voice command.
 */
class EspG2p(private val context: Context) {
    private val lock = Mutex()
    private val cache = HashMap<String, String?>()  // word -> ARPAbet, null = not in the dictionary

    /** Phonemes for [name] ("air conditioner" -> "fR KcNDgscNk"), or null if a word is unknown. */
    suspend fun phonemes(name: String): String? {
        val words = words(name)
        if (words.isEmpty()) return null
        lookup(words + words.flatMap { splits(it) }.flatMap { listOf(it.first, it.second) })
        val out = words.map { w ->
            cache[w]?.let { map(it) } ?: splits(w).firstOrNull { cache[it.first] != null && cache[it.second] != null }
                ?.let { map(cache[it.first]!!) + map(cache[it.second]!!) } ?: return null
        }
        return out.joinToString(" ").takeIf { it.length < 48 }
    }

    private fun words(name: String): List<String> =
        name.lowercase().split(Regex("[^a-z0-9']+")).filter { it.isNotEmpty() }
            .flatMap { w -> if (w.all(Char::isDigit)) NUMBERS.getOrNull(w.toIntOrNull() ?: -1)?.split(" ") ?: listOf(w) else listOf(w) }

    private fun splits(w: String) = if (w.length < 5) emptyList() else (2..w.length - 2).map { w.take(it) to w.drop(it) }

    // Reads the dictionary once per batch of new words (one pass over 3 MB, a fraction of a second).
    private suspend fun lookup(words: List<String>) = lock.withLock {
        val need = words.filter { it !in cache }.toHashSet()
        if (need.isEmpty()) return@withLock
        withContext(Dispatchers.IO) {
            context.assets.open("cmudict.dict").bufferedReader().useLines { lines ->
                for (line in lines) {
                    val sp = line.indexOf(' ')
                    if (sp <= 0) continue
                    val w = line.substring(0, sp)
                    if (w in need) { cache[w] = line.substring(sp + 1); need.remove(w); if (need.isEmpty()) break }
                }
            }
        }
        need.forEach { cache[it] = null }
    }

    private fun map(arpabet: String) = arpabet.split(' ').joinToString("") { ALPHABET[it] ?: "" }

    companion object {
        // esp-sr tool/multinet_g2p.py, the default alphabet (commit 7cbae15).
        private val ALPHABET = mapOf(
            "AE1" to "a", "N" to "N", "OW1" to "b", "V" to "V", "AH0" to "c", "L" to "L", "F" to "F", "EY1" to "d",
            "S" to "S", "B" to "B", "R" to "R", "AO1" to "e", "D" to "D", "AH1" to "c", "EH1" to "f", "OW0" to "b",
            "IH0" to "g", "G" to "G", "HH" to "h", "K" to "K", "IH1" to "g", "W" to "W", "AY1" to "i", "T" to "T",
            "M" to "M", "Z" to "Z", "DH" to "j", "ER0" to "k", "P" to "P", "NG" to "l", "IY1" to "m", "AA1" to "n",
            "Y" to "Y", "UW1" to "o", "IY0" to "m", "EH2" to "f", "CH" to "p", "AE0" to "a", "JH" to "q", "ZH" to "r",
            "AA2" to "n", "SH" to "s", "AW1" to "t", "OY1" to "u", "AW2" to "t", "IH2" to "g", "AE2" to "a", "EY2" to "d",
            "ER1" to "k", "TH" to "v", "UH1" to "w", "UW2" to "o", "OW2" to "b", "AY2" to "i", "UW0" to "o", "AH2" to "c",
            "EH0" to "f", "AW0" to "t", "AO2" to "e", "AO0" to "e", "UH0" to "w", "UH2" to "w", "AA0" to "n", "AY0" to "i",
            "IY2" to "m", "EY0" to "d", "ER2" to "k", "OY2" to "u", "OY0" to "u",
        )
        private val NUMBERS = listOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
            "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
        )
    }
}
