package org.nxy.bridge.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.byValue
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.yield
import org.nxy.bridge.BuildConfig

/**
 * 简易密码校验对话框，仅接受数字输入。
 */
@Composable
fun PasswordDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onSuccess: () -> Unit
) {
    if (!visible) return

    val password = rememberTextFieldState()
    val passwordCorrect = password.text.contentEquals(BuildConfig.PASSWORD)
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(passwordCorrect) {
        if (passwordCorrect) {
            error = null
            onSuccess()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        title = { Text("解锁") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedSecureTextField(
                    state = password,
                    inputTransformation = InputTransformation.byValue { _, proposed ->
                        proposed.filter { it.isDigit() }
                    },
                    label = { Text("管理密码") },
                    isError = error != null,
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Done, keyboardType = KeyboardType.NumberPassword
                    ),
                    onKeyboardAction = {
                        if (!passwordCorrect) {
                            error = "密码错误"
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
                if (error != null) {
                    Text(
                        error!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    )

    LaunchedEffect(true) {
        if (visible) {
            withFrameNanos { }
            // 让出一帧以确保焦点与键盘弹出时序
            yield()
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
}