package neth.iecal.curbox.ui

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import neth.iecal.curbox.R

/** Slides toward a screen that is ahead, and back again when it is popped. */
fun FragmentTransaction.moveForward(): FragmentTransaction = setCustomAnimations(
    R.anim.screen_forward_enter,
    R.anim.screen_forward_exit,
    R.anim.screen_back_enter,
    R.anim.screen_back_exit
)

/** Slides toward a screen that is behind, such as a tab to the left. */
fun FragmentTransaction.moveBack(): FragmentTransaction = setCustomAnimations(
    R.anim.screen_back_enter,
    R.anim.screen_back_exit
)

fun FragmentManager.openScreen(screen: Fragment) {
    beginTransaction()
        .setReorderingAllowed(true)
        .moveForward()
        .replace(R.id.fragment_holder, screen)
        .addToBackStack(null)
        .commit()
}

/** Opens [screen] while keeping the view of [current], so unsaved edits are still there on return. */
fun FragmentManager.openScreenOver(current: Fragment, screen: Fragment) {
    beginTransaction()
        .setReorderingAllowed(true)
        .moveForward()
        .hide(current)
        .add(R.id.fragment_holder, screen)
        .addToBackStack(null)
        .commit()
}
