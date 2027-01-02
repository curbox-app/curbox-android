package neth.iecal.curbox.ui.activity

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.fragments.main.share.RuleImportFragment
import neth.iecal.curbox.ui.fragments.main.share.RuleImportViewModel
import neth.iecal.curbox.utils.OnboardingState

/**
 * Opens a .cbox file of shared rules, from another app or from inside Curbox, and lets the user
 * look through and change them before they are added.
 */
class RuleImportActivity : AppCompatActivity() {

    companion object {
        fun open(context: Context, uri: Uri) {
            context.startActivity(
                Intent(context, RuleImportActivity::class.java)
                    .setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }
    }

    private val viewModel: RuleImportViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Rules are added to a finished setup, so the user is sent there first.
        if (OnboardingState.shouldShow(this)) {
            Toast.makeText(this, R.string.rule_import_finish_setup, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, FragmentActivity::class.java))
            finish()
            return
        }
        enableEdgeToEdge()
        setContentView(R.layout.activity_rule_import)
        val holder = findViewById<android.view.View>(R.id.fragment_holder)
        ViewCompat.setOnApplyWindowInsetsListener(holder) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        viewModel.load(fileUri(intent))
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_holder, RuleImportFragment())
                .commit()
        }
    }

    private fun fileUri(intent: Intent): Uri? = when (intent.action) {
        Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        else -> intent.data
    }
}
