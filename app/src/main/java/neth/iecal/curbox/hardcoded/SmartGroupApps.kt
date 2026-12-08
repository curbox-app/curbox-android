package neth.iecal.curbox.hardcoded

import neth.iecal.curbox.ui.fragments.main.usage.SmartAppCategory

/**
 * Categories for popular apps that leave the Play Store category empty or set it to
 * something too broad. Used before the system category when building smart groups.
 */
val SMART_GROUP_APP_CATEGORIES: Map<String, SmartAppCategory> = mapOf(
    "com.instagram.android" to SmartAppCategory.SOCIAL,
    "com.instagram.barcelona" to SmartAppCategory.SOCIAL,
    "com.facebook.katana" to SmartAppCategory.SOCIAL,
    "com.facebook.lite" to SmartAppCategory.SOCIAL,
    "com.twitter.android" to SmartAppCategory.SOCIAL,
    "com.snapchat.android" to SmartAppCategory.SOCIAL,
    "com.reddit.frontpage" to SmartAppCategory.SOCIAL,
    "com.zhiliaoapp.musically" to SmartAppCategory.SOCIAL,
    "com.ss.android.ugc.trill" to SmartAppCategory.SOCIAL,
    "com.pinterest" to SmartAppCategory.SOCIAL,
    "com.tumblr" to SmartAppCategory.SOCIAL,
    "xyz.blueskyweb.app" to SmartAppCategory.SOCIAL,
    "com.google.android.youtube" to SmartAppCategory.VIDEO,
    "app.revanced.android.youtube" to SmartAppCategory.VIDEO,
    "org.schabi.newpipe" to SmartAppCategory.VIDEO,
    "com.netflix.mediaclient" to SmartAppCategory.VIDEO,
    "tv.twitch.android.app" to SmartAppCategory.VIDEO,
    "com.amazon.avod.thirdpartyclient" to SmartAppCategory.VIDEO,
    "com.disney.disneyplus" to SmartAppCategory.VIDEO,
    "in.startv.hotstar" to SmartAppCategory.VIDEO,
)

/** Apps people need to reach others, like chat and email. Smart groups never suggest blocking these. */
val SMART_GROUP_NEVER_SUGGEST: Set<String> = setOf(
    "com.whatsapp",
    "com.whatsapp.w4b",
    "org.telegram.messenger",
    "org.telegram.messenger.web",
    "org.thoughtcrime.securesms",
    "com.google.android.apps.messaging",
    "com.samsung.android.messaging",
    "com.android.mms",
    "com.facebook.orca",
    "com.discord",
    "com.viber.voip",
    "jp.naver.line.android",
    "com.kakao.talk",
    "com.tencent.mm",
    "com.zing.zalo",
    "com.imo.android.imoim",
    "im.vector.app",
    "ch.threema.app",
    "com.Slack",
    "com.microsoft.teams",
    "us.zoom.videomeetings",
    "com.google.android.apps.dynamite",
    "com.google.android.apps.tachyon",
    "com.google.android.dialer",
    "com.android.dialer",
    "com.samsung.android.dialer",
    "com.google.android.gm",
    "com.microsoft.office.outlook",
    "com.samsung.android.email.provider",
    "ch.protonmail.android",
    "com.fsck.k9",
    "eu.faircode.email",
)
