package dk.familietavlen

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dk.familietavlen.ui.FamilietavlenApp
import dk.familietavlen.ui.tema.FamilietavlenTema

class MainActivity : ComponentActivity() {

    private val vm: FamilieViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val data by vm.data.collectAsStateWithLifecycle()
            val idag by vm.idag.collectAsStateWithLifecycle()
            val indlaest by vm.indlaest.collectAsStateWithLifecycle()
            FamilietavlenTema {
                if (indlaest) FamilietavlenApp(data, idag, vm)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.opdaterDato()
    }
}
