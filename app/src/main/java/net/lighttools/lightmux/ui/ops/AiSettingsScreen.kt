package net.lighttools.lightmux.ui.ops

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import net.lighttools.lightmux.R
import net.lighttools.lightmux.ops.AiClient
import net.lighttools.lightmux.ops.AiConfig
import net.lighttools.lightmux.ops.AiConfigStore
import net.lighttools.lightmux.ui.common.BackButton

class AiSettingsViewModel(private val store: AiConfigStore) : ViewModel() {
    var baseUrl by mutableStateOf("")
    var model by mutableStateOf("")
    var apiKey by mutableStateOf("")
    var status by mutableStateOf<String?>(null); private set
    var statusOk by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set

    init {
        viewModelScope.launch {
            val c = store.snapshot()
            baseUrl = c.baseUrl; model = c.model; apiKey = c.apiKey
        }
    }

    private fun current() = AiConfig(baseUrl.trim(), model.trim(), apiKey.trim())

    fun save(savedText: String) {
        viewModelScope.launch {
            store.save(current())
            status = savedText; statusOk = true
        }
    }

    /** 先存再测：测通了用户多半直接返回，不该让他再点一次保存。 */
    fun test(okText: (String) -> String) {
        busy = true
        status = null
        viewModelScope.launch {
            try {
                store.save(current())
                val reply = AiClient.chat(current(), "You are a connectivity test.", "Reply with the single word: OK")
                status = okText(reply.trim().take(40)); statusOk = true
            } catch (e: Exception) {
                status = e.message ?: e.javaClass.simpleName; statusOk = false
            } finally {
                busy = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSettingsScreen(vm: AiSettingsViewModel, onBack: () -> Unit) {
    val saved = stringResource(R.string.ops_ai_saved)
    val okFmt = stringResource(R.string.ops_ai_test_ok)
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.ops_ai_settings)) }, navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.ops_ai_settings_help), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = vm.baseUrl, onValueChange = { vm.baseUrl = it }, singleLine = true,
                label = { Text(stringResource(R.string.ops_ai_base_url)) },
                placeholder = { Text("https://api.deepseek.com/v1") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = vm.model, onValueChange = { vm.model = it }, singleLine = true,
                label = { Text(stringResource(R.string.ops_ai_model)) },
                placeholder = { Text("deepseek-chat") },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = vm.apiKey, onValueChange = { vm.apiKey = it }, singleLine = true,
                label = { Text(stringResource(R.string.ops_ai_key)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.save(saved) }) { Text(stringResource(R.string.ops_ai_save)) }
                OutlinedButton(onClick = { vm.test { okFmt.format(it) } }, enabled = !vm.busy && vm.baseUrl.isNotBlank() && vm.model.isNotBlank()) {
                    Text(stringResource(R.string.ops_ai_test))
                }
            }
            vm.status?.let {
                Text(it, color = if (vm.statusOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
