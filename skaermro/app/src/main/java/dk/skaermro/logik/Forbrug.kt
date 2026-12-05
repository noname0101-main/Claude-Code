package dk.skaermro.logik

/*
 * Udregner, hvor længe hver app har været fremme på skærmen, ud fra Androids
 * brugslog (UsageStatsManager.queryEvents). Loggen siger "app X kom frem" og
 * "app X forsvandt". Vi lægger tiden imellem sammen.
 */

enum class Brugstype { FREM, VAEK, SKAERM_SLUKKET }

data class Brugsbegivenhed(val pakke: String, val type: Brugstype, val tid: Long)

/**
 * @param fra starten af perioden (typisk midnat)
 * @param til slutningen af perioden (typisk nu)
 * @return millisekunder pr. pakkenavn
 */
fun forbrugPrApp(begivenheder: List<Brugsbegivenhed>, fra: Long, til: Long): Map<String, Long> {
    val tid = HashMap<String, Long>()
    val set = HashSet<String>()
    var nuvaerende: String? = null
    var start = fra

    fun luk(slut: Long) {
        val p = nuvaerende ?: return
        val varighed = (minOf(slut, til) - maxOf(start, fra)).coerceAtLeast(0)
        tid[p] = (tid[p] ?: 0) + varighed
        nuvaerende = null
    }

    for (b in begivenheder.sortedBy { it.tid }) {
        if (b.tid > til) break
        when (b.type) {
            Brugstype.FREM -> {
                if (nuvaerende != b.pakke) {
                    luk(b.tid)
                    nuvaerende = b.pakke
                    start = b.tid
                }
            }
            Brugstype.VAEK -> {
                if (nuvaerende == b.pakke) {
                    luk(b.tid)
                } else if (nuvaerende == null && b.pakke !in set) {
                    // Appen var allerede fremme, da perioden begyndte.
                    tid[b.pakke] = (tid[b.pakke] ?: 0) + (b.tid - fra).coerceAtLeast(0)
                }
            }
            Brugstype.SKAERM_SLUKKET -> luk(b.tid)
        }
        set += b.pakke
    }
    luk(til)
    return tid.filterValues { it > 0 }
}
