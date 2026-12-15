package com.weiboreopen.app

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.weiboreopen.app.design.WeiboDropdownMenu
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.WEIBO_HOME

@Composable
internal fun ProfileShareMenu(uid: String) {
    val app = LocalAppWorkspace.current
    var open by remember(uid) { mutableStateOf(false) }
    Box {
        SocialIconButton(SocialGlyph.More, { open = true }, label = "作者更多")
        WeiboDropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                text = { Text("分享用户") },
                onClick = {
                    open = false
                    app.shareText("${WEIBO_HOME}u/${Uri.encode(uid)}", "分享用户")
                },
            )
        }
    }
}
