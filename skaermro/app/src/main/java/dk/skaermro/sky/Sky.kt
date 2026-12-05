package dk.skaermro.sky

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import dk.skaermro.logik.nyeRegler
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Barn
import dk.skaermro.model.Enhed
import dk.skaermro.model.Familie
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Placering
import dk.skaermro.model.Regler
import dk.skaermro.model.Status
import dk.skaermro.opsaetning.FirebaseKonfig
import dk.skaermro.opsaetning.KonfigFejl
import dk.skaermro.opsaetning.Lager
import dk.skaermro.opsaetning.QrIndhold
import dk.skaermro.opsaetning.aktuelKonfig
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.security.SecureRandom

/**
 * Alt, der går til og fra familiens Firebase-projekt. Der er ingen server:
 * telefonerne læser og skriver direkte i Firestore, og sikkerhedsreglerne
 * (firebase/firestore.rules) bestemmer, hvem der må hvad.
 */
object Sky {

    /** Hvor længe en QR-kode til parring virker. */
    const val PARRING_MINUTTER = 30

    /** Starter Firebase med familiens opsætning. Returnerer false, hvis der ingen opsætning er endnu. */
    fun start(context: Context): Boolean {
        val konfig = aktuelKonfig(context) ?: return false
        start(context, konfig)
        return true
    }

    fun start(context: Context, konfig: FirebaseKonfig) {
        val eksisterende = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
        if (eksisterende != null) {
            if (eksisterende.options.projectId == konfig.projektId && eksisterende.options.applicationId == konfig.appId) return
            eksisterende.delete()
        }
        val options = FirebaseOptions.Builder()
            .setApiKey(konfig.apiKey)
            .setApplicationId(konfig.appId)
            .setProjectId(konfig.projektId)
            .build()
        FirebaseApp.initializeApp(context.applicationContext, options)
    }

    val erStartet: Boolean get() = runCatching { FirebaseApp.getInstance() }.isSuccess

    private val auth get() = FirebaseAuth.getInstance()
    private val db get() = FirebaseFirestore.getInstance()

    val bruger get() = if (erStartet) auth.currentUser else null

    fun logUd() = auth.signOut()

    private fun familie(fid: String) = db.collection("familier").document(fid)
    private fun barn(fid: String, bid: String) = familie(fid).collection("boern").document(bid)
    private fun haendelser(fid: String, bid: String) = barn(fid, bid).collection("haendelser")
    private fun ikoner(fid: String) = familie(fid).collection("ikoner")

    private fun nyKode(): String {
        val tegn = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return (1..24).map { tegn[r.nextInt(tegn.length)] }.joinToString("")
    }

    // ---------------- Forælderen ----------------

    suspend fun mineFamilier(): List<Familie> {
        val uid = bruger?.uid ?: return emptyList()
        return db.collection("familier").whereArrayContains("foraeldre", uid).get().await()
            .documents.map { familieFra(it.id, it.data ?: emptyMap()) }
    }

    /**
     * De adresser, en invitation til brugeren kan stå på: en bekræftet e-mail og
     * et telefonnummer. En e-mail, der ikke er bekræftet, tæller ikke (se reglerne).
     */
    fun mineAdresser(): List<String> {
        val b = bruger ?: return emptyList()
        return listOfNotNull(b.email?.lowercase()?.takeIf { b.isEmailVerified }, b.phoneNumber?.takeIf { it.isNotBlank() })
    }

    /** Navnet, de andre forældre ser. */
    fun visningsnavn(): String {
        val b = bruger ?: return "Forælder"
        return b.displayName?.takeIf { it.isNotBlank() } ?: b.email ?: b.phoneNumber ?: "Forælder"
    }

    suspend fun invitationer(): List<Familie> {
        // Én forespørgsel pr. adresse, så sikkerhedsreglerne kan se, at de er lovlige.
        return mineAdresser().flatMap { adresse ->
            db.collection("familier").whereArrayContains("inviterede", adresse).get().await().documents
        }.distinctBy { it.id }.map { familieFra(it.id, it.data ?: emptyMap()) }
    }

    suspend fun opretFamilie(navn: String): String {
        val b = bruger ?: throw IllegalStateException("Ikke logget ind")
        val ref = db.collection("familier").document()
        ref.set(
            mapOf(
                "navn" to navn,
                "foraeldre" to listOf(b.uid),
                "foraeldreNavne" to mapOf(b.uid to visningsnavn().take(60)),
                "inviterede" to emptyList<String>(),
                "oprettet" to System.currentTimeMillis(),
            ),
        ).await()
        return ref.id
    }

    suspend fun tagImodInvitation(fid: String) {
        val b = bruger ?: throw IllegalStateException("Ikke logget ind")
        familie(fid).update(
            mapOf(
                "foraeldre" to FieldValue.arrayUnion(b.uid),
                "inviterede" to FieldValue.arrayRemove(*mineAdresser().toTypedArray()),
                "foraeldreNavne.${b.uid}" to visningsnavn().take(60),
            ),
        ).await()
    }

    suspend fun inviter(fid: String, email: String) {
        familie(fid).update("inviterede", FieldValue.arrayUnion(email.trim().lowercase())).await()
    }

    suspend fun fjernInvitation(fid: String, email: String) {
        familie(fid).update("inviterede", FieldValue.arrayRemove(email)).await()
    }

    fun lytTilFamilie(fid: String): Flow<Familie?> = callbackFlow {
        val l = familie(fid).addSnapshotListener { snap, fejl ->
            if (fejl != null) { close(fejl); return@addSnapshotListener }
            trySend(snap?.data?.let { familieFra(snap.id, it) })
        }
        awaitClose { l.remove() }
    }

    fun lytTilBoern(fid: String): Flow<List<Barn>> = callbackFlow {
        val l = familie(fid).collection("boern").addSnapshotListener { snap, fejl ->
            if (fejl != null) { close(fejl); return@addSnapshotListener }
            trySend(snap?.documents?.map { barnFra(it.id, it.data ?: emptyMap()) }?.sortedBy { it.navn } ?: emptyList())
        }
        awaitClose { l.remove() }
    }

    fun lytTilHaendelser(fid: String, bid: String, antal: Long = 30): Flow<List<Haendelse>> = callbackFlow {
        val l = haendelser(fid, bid).orderBy("tid", Query.Direction.DESCENDING).limit(antal)
            .addSnapshotListener { snap, fejl ->
                if (fejl != null) { close(fejl); return@addSnapshotListener }
                trySend(snap?.documents?.map { haendelseFra(it.id, it.data ?: emptyMap()) } ?: emptyList())
            }
        awaitClose { l.remove() }
    }

    /**
     * Et barns seneste hændelser, mens telefonen lytter. Bruges af
     * BeskedTjeneste, så forælderen får besked med det samme.
     */
    fun lytTilNyeHaendelser(fid: String, bid: String, antal: Long = 30): Flow<HaendelsesBillede> = callbackFlow {
        // Indtil Firestore har svaret første gang, kan "nye" hændelser være nogle, der lå der i forvejen.
        var hentet = false
        val l = haendelser(fid, bid).orderBy("tid", Query.Direction.DESCENDING).limit(antal)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snap, fejl ->
                if (fejl != null) { close(fejl); return@addSnapshotListener }
                if (snap == null) return@addSnapshotListener
                val aendringer = snap.documentChanges
                fun af(type: DocumentChange.Type) = aendringer.filter { it.type == type }.map { haendelseFra(it.document.id, it.document.data) }
                trySend(
                    HaendelsesBillede(
                        alle = snap.documents.map { haendelseFra(it.id, it.data ?: emptyMap()) },
                        nye = af(DocumentChange.Type.ADDED),
                        besvarede = af(DocumentChange.Type.MODIFIED).filter { it.svar != null },
                        live = hentet,
                    ),
                )
                if (!snap.metadata.isFromCache) hentet = true
            }
        awaitClose { l.remove() }
    }

    /** Hændelser fra alle børn efter et tidspunkt. Bruges, når forælderens telefon kigger efter beskeder hvert kvarter. */
    suspend fun nyeHaendelser(efter: Long): List<BarnetsHaendelser> = buildList {
        for (f in mineFamilier()) {
            val boern = familie(f.id).collection("boern").get().await().documents.map { barnFra(it.id, it.data ?: emptyMap()) }
            for (b in boern) {
                val nye = haendelser(f.id, b.id).whereGreaterThan("tid", efter).get().await().documents
                    .map { haendelseFra(it.id, it.data ?: emptyMap()) }
                if (nye.isNotEmpty()) add(BarnetsHaendelser(f.id, b, nye))
            }
        }
    }

    /**
     * Ændrer barnets regler ud fra dem, der står i Firestore lige nu, så en
     * ændring fra den anden forælder ikke går tabt. [aendring] returnerer null,
     * hvis intet skal ændres. Bruges, når forælderen svarer fra en notifikation.
     */
    suspend fun aendrRegler(fid: String, bid: String, aendring: (Regler) -> Regler?): Regler? {
        val ref = barn(fid, bid)
        return db.runTransaction { tx ->
            val nu = reglerFra(tx.get(ref).get("regler"))
            val ny = aendring(nu)
            if (ny != null && ny != nu) tx.update(ref, "regler", ny.tilMap())
            ny
        }.await()
    }

    /** Opretter et barn og returnerer barnets id og koden til QR-koden. */
    suspend fun opretBarn(fid: String, navn: String, emoji: String): Pair<String, String> {
        val ref = familie(fid).collection("boern").document()
        val kode = nyKode()
        ref.set(
            mapOf(
                "navn" to navn,
                "emoji" to emoji,
                "enhedUid" to null,
                "regler" to nyeRegler(System.currentTimeMillis()).tilMap(),
                "parring" to mapOf("kode" to kode, "udloeber" to System.currentTimeMillis() + PARRING_MINUTTER * 60_000L),
                "oprettet" to System.currentTimeMillis(),
            ),
        ).await()
        return ref.id to kode
    }

    /** Ny QR-kode, fx hvis barnet får en ny telefon. Den gamle telefon mister forbindelsen. */
    suspend fun nyParring(fid: String, bid: String): String {
        val kode = nyKode()
        barn(fid, bid).update(
            mapOf(
                "enhedUid" to null,
                "parring" to mapOf("kode" to kode, "udloeber" to System.currentTimeMillis() + PARRING_MINUTTER * 60_000L),
            ),
        ).await()
        return kode
    }

    suspend fun gemRegler(fid: String, bid: String, regler: Regler) {
        barn(fid, bid).update("regler", regler.tilMap()).await()
    }

    suspend fun omdoebBarn(fid: String, bid: String, navn: String, emoji: String) {
        barn(fid, bid).update(mapOf("navn" to navn, "emoji" to emoji)).await()
    }

    suspend fun bedOmPlacering(fid: String, bid: String) {
        barn(fid, bid).update("kommando.placering", System.currentTimeMillis()).await()
    }

    /** Sletter barnet og dets hændelser. Barnets telefon holder så op med at spærre. */
    suspend fun fjernBarn(fid: String, bid: String) {
        haendelser(fid, bid).get().await().documents.forEach { it.reference.delete().await() }
        barn(fid, bid).delete().await()
    }

    // ---------------- Barnets telefon ----------------

    /** Parrer denne telefon med barnet i QR-koden. Returnerer barnets navn. */
    suspend fun parTelefon(context: Context, qr: QrIndhold, enhed: Enhed): String {
        if (!qr.erParring) throw KonfigFejl("Det er ikke en QR-kode til et barns telefon.")
        start(context, qr.konfig)
        val uid = (auth.currentUser ?: auth.signInAnonymously().await().user)?.uid
            ?: throw KonfigFejl("Kunne ikke logge ind hos Firebase.")
        val ref = barn(qr.familieId!!, qr.barnId!!)
        try {
            ref.update(
                mapOf(
                    "enhedUid" to uid,
                    "parringsbevis" to qr.kode,
                    "parring" to null,
                    "enhed" to enhed.tilMap(),
                ),
            ).await()
        } catch (e: Exception) {
            throw KonfigFejl("Telefonen kunne ikke parres. QR-koden er måske for gammel (den virker i $PARRING_MINUTTER minutter), eller den er allerede brugt. Lav en ny på forælderens telefon.")
        }
        val snap = ref.get().await()
        return barnFra(snap.id, snap.data ?: emptyMap()).navn
    }

    /** Barnets eget dokument. Sender null, hvis forælderen har fjernet telefonen. */
    fun lytTilMigSelv(fid: String, bid: String): Flow<Barn?> = callbackFlow {
        val l = barn(fid, bid).addSnapshotListener { snap, fejl ->
            if (fejl != null) {
                // Ingen adgang betyder, at telefonen ikke længere hører til barnet.
                if (fejl.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) trySend(null)
                return@addSnapshotListener
            }
            trySend(if (snap != null && snap.exists()) barnFra(snap.id, snap.data ?: emptyMap()) else null)
        }
        awaitClose { l.remove() }
    }

    /** Spørger serveren, om telefonen virkelig er fjernet fra barnet (og ikke bare er offline). */
    suspend fun erFjernet(fid: String, bid: String): Boolean = try {
        val snap = barn(fid, bid).get(Source.SERVER).await()
        !snap.exists() || snap.getString("enhedUid") != auth.currentUser?.uid
    } catch (e: FirebaseFirestoreException) {
        e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
    } catch (e: Exception) {
        false
    }

    suspend fun sendStatus(fid: String, bid: String, status: Status, apps: List<AppInfo>?, placering: Placering?) {
        val felter = buildMap<String, Any?> {
            put("status", status.tilMap())
            if (apps != null) put("apps", apps.tilAppListe())
            if (placering != null) put("placering", placering.tilMap())
        }
        barn(fid, bid).update(felter).await()
    }

    /**
     * Sender appernes logoer, så forældrene kan se dem. Logoerne ligger på
     * familien, så to børn med samme app deler logoet.
     */
    suspend fun sendIkoner(fid: String, bid: String, ikoner: List<Pair<String, ByteArray>>) {
        for (del in ikoner.chunked(50)) {
            val batch = db.batch()
            for ((pakke, billede) in del) {
                batch.set(
                    ikoner(fid).document(pakke),
                    mapOf("billede" to Blob.fromBytes(billede), "tid" to System.currentTimeMillis(), "barn" to bid),
                )
            }
            batch.commit().await()
        }
    }

    /**
     * En apps logo, eller null, hvis barnets telefon ikke har sendt det endnu.
     * Kaster PERMISSION_DENIED, hvis familiens sikkerhedsregler er fra før logoerne.
     */
    suspend fun hentIkon(fid: String, pakke: String): ByteArray? =
        ikoner(fid).document(pakke).get().await().getBlob("billede")?.toBytes()

    suspend fun skrivHaendelse(fid: String, bid: String, type: HaendelsesType, tekst: String, pakke: String? = null) {
        fun felter(medPakke: Boolean) = buildMap {
            put("type", type.noegle)
            put("tekst", tekst.take(500))
            put("tid", System.currentTimeMillis())
            if (medPakke && pakke != null) put("pakke", pakke.take(255))
        }
        try {
            haendelser(fid, bid).add(felter(medPakke = true)).await()
        } catch (e: FirebaseFirestoreException) {
            // Familiens sikkerhedsregler er fra før Skærmro 1.3 og kender ikke "pakke". Send uden.
            if (pakke == null || e.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw e
            haendelser(fid, bid).add(felter(medPakke = false)).await()
        }
    }

    /** Forældrene svarer på barnets anmodninger: "ja" eller "nej". */
    suspend fun svarPaa(fid: String, bid: String, ids: List<String>, svar: String) {
        if (ids.isEmpty()) return
        val batch = db.batch()
        ids.distinct().forEach { batch.update(haendelser(fid, bid).document(it), "svar", svar) }
        batch.commit().await()
    }
}

/** Et øjebliksbillede af et barns seneste hændelser, og hvad der er sket siden sidst. */
class HaendelsesBillede(
    val alle: List<Haendelse>,
    /** Hændelser, der ikke var med i det forrige billede. */
    val nye: List<Haendelse>,
    /** Anmodninger, som en forælder lige har svaret på. */
    val besvarede: List<Haendelse>,
    /** Hændelserne i [nye] er kommet, mens telefonen lyttede. Ellers lå de der i forvejen. */
    val live: Boolean,
)

class BarnetsHaendelser(val fid: String, val barn: Barn, val haendelser: List<Haendelse>)
