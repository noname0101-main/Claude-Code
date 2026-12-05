package dk.skaermro.foraelder

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dk.skaermro.Notifikationer
import dk.skaermro.logik.HurtigtSvar
import dk.skaermro.logik.beskedNoegle
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Barn
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Regler
import dk.skaermro.opsaetning.Lager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Notifikationerne på forælderens telefon: kanal, knapper, låseskærm og at intet vises to gange. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class BeskederNotifikationTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val nm = ctx.getSystemService(NotificationManager::class.java)
    private val nu = System.currentTimeMillis()
    private val youtube = "com.google.android.youtube"
    private val emma = Barn(
        id = "emma", navn = "Emma", emoji = "🦊",
        regler = Regler(dagligGraense = 120, nyeAppsFra = 1),
        apps = listOf(AppInfo(youtube, "YouTube")),
    )

    private fun h(id: String, type: HaendelsesType = HaendelsesType.ANMODNING, tid: Long = nu - 1_000, pakke: String? = youtube) =
        Haendelse(id, type, "Emma beder om mere tid i YouTube.", tid, pakke)

    private fun fund(vararg hs: Haendelse) = hs.map { Beskeder.Fund("fam", emma, it, hs.toList()) }

    private fun notifikation(h: Haendelse): Notification? = shadowOf(nm).getNotification(beskedNoegle(emma.id, h), Beskeder.ID)

    @Before
    fun foer() {
        Notifikationer.opretKanaler(ctx)
        // Forælderen har brugt Skærmro før: alt til og med for en time siden er set.
        Lager(ctx).sidstSetHaendelse = nu - 60 * 60_000L
        Lager(ctx).vist = emptyList()
    }

    @Test
    fun anmodningVisesMedKnapperOgHoejPrioritet() {
        val a = h("a")
        Beskeder.vis(ctx, fund(a), live = true)
        val n = notifikation(a)
        assertNotNull(n)
        n!!
        assertEquals(Notifikationer.KANAL_ANMODNINGER, n.channelId)
        assertEquals(listOf("Nej", "+15 min", "+30 min"), n.actions.map { it.title.toString() })
        // På låseskærmen vises hverken teksten eller knapperne.
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        assertTrue(n.actions.all { it.isAuthenticationRequired })
        assertTrue(n.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Lås telefonen op"))
    }

    @Test
    fun knappenBaererSvaret() {
        val a = h("a")
        val b = h("b", tid = nu - 5 * 60_000L)
        Beskeder.vis(ctx, fund(a, b), live = true)
        val handling = notifikation(a)!!.actions.last()
        val intent = shadowOf(handling.actionIntent).savedIntent
        val svar = SvarModtager.Svar.fra(intent)!!
        assertEquals(HurtigtSvar.PLUS_30, svar.svar)
        assertEquals("fam", svar.fid)
        assertEquals("emma", svar.bid)
        assertEquals("YouTube", svar.appNavn)
        assertEquals(setOf("a", "b"), svar.ids.toSet())
    }

    @Test
    fun almindeligHaendelseHarIngenKnapper() {
        val g = h("g", type = HaendelsesType.GRAENSE_NAAET)
        Beskeder.vis(ctx, fund(g), live = true)
        val n = notifikation(g)!!
        assertEquals(Notifikationer.KANAL_HAENDELSER, n.channelId)
        assertNull(n.actions)
    }

    @Test
    fun intetVisesToGange() {
        val a = h("a")
        Beskeder.vis(ctx, fund(a), live = true)
        nm.cancelAll()
        // Kvartersarbejderen finder den samme hændelse bagefter.
        Beskeder.vis(ctx, fund(a), live = false)
        assertNull(notifikation(a))
    }

    @Test
    fun detGamleVisesIkkeFoersteGang() {
        val lager = Lager(ctx)
        lager.sidstSetHaendelse = 0
        lager.vist = null
        val a = h("a", tid = nu - 60_000L)
        Beskeder.vis(ctx, fund(a), live = false)
        assertNull(notifikation(a))
        assertTrue(lager.sidstSetHaendelse >= nu)
    }

    @Test
    fun svarFjernerBeskeden() {
        val a = h("a")
        Beskeder.vis(ctx, fund(a), live = true)
        assertNotNull(notifikation(a))
        Beskeder.besvaret(ctx, emma.id, listOf(a.copy(svar = "ja")))
        assertNull(notifikation(a))
    }

    @Test
    fun mangeHaendelserSamlesMenAnmodningerVisesHverForSig() {
        val graenser = (1..6).map { h("g$it", type = HaendelsesType.GRAENSE_NAAET, tid = nu - it * 1_000L) }
        val a = h("a")
        Beskeder.vis(ctx, fund(*(graenser + a).toTypedArray()), live = false)
        assertNotNull(notifikation(a))
        assertNull(notifikation(graenser.first()))
        assertEquals(2, shadowOf(nm).allNotifications.size)
    }
}
