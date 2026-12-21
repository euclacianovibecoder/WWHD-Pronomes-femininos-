package br.com.wwhdfeminino.studio

import android.os.Bundle
import android.content.Context
import android.net.Uri
import java.util.UUID
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL

data class StudioScript(
    val id: String,
    val filename: String,
    val execution: String
)

data class StudioReport(
    val id: String,
    val filename: String,
    val size: Long
)

suspend fun apiGet(
    base: String,
    path: String,
    token: String? = null
): JSONObject = withContext(Dispatchers.IO) {
    val connection = (URL(base.trimEnd('/') + path)
        .openConnection() as HttpURLConnection)

    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 5000
        connection.readTimeout = 10000
        connection.setRequestProperty("Accept", "application/json")

        if (!token.isNullOrBlank()) {
            connection.setRequestProperty(
                "Authorization",
                "Bearer $token"
            )
        }

        val code = connection.responseCode
        val stream = if (code in 200..299) {
            connection.inputStream
        } else {
            connection.errorStream
        }

        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""

        if (code !in 200..299) {
            throw Exception("HTTP $code: $body")
        }

        JSONObject(body)
    } finally {
        connection.disconnect()
    }
}


suspend fun apiUploadZip(
    base: String,
    token: String,
    context: Context,
    uri: Uri
): JSONObject = withContext(Dispatchers.IO) {
    val boundary = "----WWHDStudio${UUID.randomUUID()}"
    val connection = (URL(base.trimEnd('/') + "/api/import")
        .openConnection() as HttpURLConnection)

    try {
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 15000
        connection.readTimeout = 180000
        connection.setRequestProperty(
            "Authorization", "Bearer $token"
        )
        connection.setRequestProperty(
            "Content-Type", "multipart/form-data; boundary=$boundary"
        )
        connection.setRequestProperty("Accept", "application/json")

        connection.outputStream.buffered().use { output ->
            val header = (
                "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"pacote.zip\"\r\n" +
                "Content-Type: application/zip\r\n\r\n"
            )
            output.write(header.toByteArray(Charsets.UTF_8))

            val input = context.contentResolver.openInputStream(uri)
                ?: throw Exception("Não foi possível abrir o ZIP.")

            input.use { source ->
                source.copyTo(output, bufferSize = 64 * 1024)
            }

            output.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
            output.flush()
        }

        val code = connection.responseCode
        val stream = if (code in 200..299) {
            connection.inputStream
        } else {
            connection.errorStream
        }
        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""

        if (code !in 200..299) {
            throw Exception("HTTP $code: $body")
        }

        JSONObject(body)
    } finally {
        connection.disconnect()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { StudioApp() }
    }
}

@Composable
fun StudioApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var server by remember {
        mutableStateOf("http://127.0.0.1:8765")
    }
    var token by remember { mutableStateOf("") }

    var status by remember {
        mutableStateOf("Configure a conexão com o Termux.")
    }

    var connected by remember { mutableStateOf(false) }
    var projectPath by remember { mutableStateOf("") }

    var scripts by remember {
        mutableStateOf<List<StudioScript>>(emptyList())
    }

    var reports by remember {
        mutableStateOf<List<StudioReport>>(emptyList())
    }

    var loading by remember { mutableStateOf(false) }
    var reportTitle by remember { mutableStateOf("") }
    var reportContent by remember { mutableStateOf<String?>(null) }

    var portuguese by remember {
        mutableStateOf<List<String>>(emptyList())
    }

    var female by remember {
        mutableStateOf<List<String>>(emptyList())
    }

    var analysis by remember {
        mutableStateOf<List<String>>(emptyList())
    }

    val ptPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let {
            try {
                val content = context.contentResolver
                    .openInputStream(it)
                    ?.bufferedReader()
                    ?.use { reader -> reader.readText() }

                if (content != null) {
                    val array = JSONArray(content)
                    portuguese = (0 until array.length()).map { i ->
                        array.getJSONObject(i).optString("texto")
                    }
                    status = "Português importado: ${portuguese.size} mensagens."
                }
            } catch (e: Exception) {
                status = "Erro ao importar português: ${e.message}"
            }
        }
    }

    val femalePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let {
            try {
                val content = context.contentResolver
                    .openInputStream(it)
                    ?.bufferedReader()
                    ?.use { reader -> reader.readText() }

                if (content != null) {
                    val array = JSONArray(content)
                    female = (0 until array.length()).map { i ->
                        array.getJSONObject(i).optString("texto")
                    }
                    status = "Patch importado: ${female.size} mensagens."
                }
            } catch (e: Exception) {
                status = "Erro ao importar patch: ${e.message}"
            }
        }
    }

    val zipPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                loading = true
                status = "Enviando pacote ZIP para análise..."
                try {
                    val result = apiUploadZip(server, token, context, uri)
                    val report = result.optJSONObject("report")
                        ?: throw Exception("O servidor não retornou o relatório.")

                    val reportData = apiGet(server, "/api/reports", token)
                    val reportArray = reportData.optJSONArray("reports")
                        ?: JSONArray()

                    reports = (0 until reportArray.length()).map { i ->
                        val item = reportArray.getJSONObject(i)
                        StudioReport(
                            item.optString("id"),
                            item.optString("filename"),
                            item.optLong("size")
                        )
                    }

                    status = "Análise concluída! Plataforma: ${report.optString("platform")}. Arquivos: ${report.optInt("total_files")}."
                } catch (e: Exception) {
                    status = "Erro na importação ZIP: ${e.message}"
                } finally {
                    loading = false
                }
            }
        }
    }

    fun connect() {
        if (token.isBlank()) {
            status = "Informe o token gerado pelo Termux."
            return
        }

        loading = true
        connected = false
        status = "Conectando ao Termux..."

        scope.launch {
            try {
                val health = apiGet(server, "/api/health")
                if (health.optString("status") != "online") {
                    throw Exception("Servidor não está online.")
                }

                val project = apiGet(server, "/api/status", token)
                val scriptData = apiGet(server, "/api/scripts", token)
                val reportData = apiGet(server, "/api/reports", token)

                val scriptArray = scriptData.optJSONArray("scripts")
                    ?: JSONArray()

                val reportArray = reportData.optJSONArray("reports")
                    ?: JSONArray()

                scripts = (0 until scriptArray.length()).map { i ->
                    val item = scriptArray.getJSONObject(i)
                    StudioScript(
                        item.optString("id"),
                        item.optString("filename"),
                        item.optString("execution")
                    )
                }

                reports = (0 until reportArray.length()).map { i ->
                    val item = reportArray.getJSONObject(i)
                    StudioReport(
                        item.optString("id"),
                        item.optString("filename"),
                        item.optLong("size")
                    )
                }

                projectPath = project.optString("project")
                connected = true
                status = "Conectado! ${scripts.size} scripts e ${reports.size} relatórios encontrados."
            } catch (e: Exception) {
                connected = false
                status = "Falha na conexão: ${e.message}"
            } finally {
                loading = false
            }
        }
    }

    fun openReport(item: StudioReport) {
        loading = true
        scope.launch {
            try {
                val encoded = URLEncoder.encode(item.id, "UTF-8")
                val result = apiGet(
                    server,
                    "/api/report?id=$encoded",
                    token
                )
                reportTitle = item.filename
                reportContent = result.optString("content")
            } catch (e: Exception) {
                status = "Erro ao abrir relatório: ${e.message}"
            } finally {
                loading = false
            }
        }
    }

    MaterialTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            Text(
                "WWHD FEMININO STUDIO",
                style = MaterialTheme.typography.h5
            )

            Text("Análise de diálogos • Wind Waker HD")

            Spacer(Modifier.height(16.dp))

            Text("INTEGRAÇÃO COM TERMUX",
                style = MaterialTheme.typography.subtitle1)

            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text("Endereço do servidor") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("Token de autenticação") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = { connect() },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (loading) "Aguarde..." else "Conectar ao Termux")
            }

            Spacer(Modifier.height(8.dp))

            Text(
                if (connected) "● CONECTADO" else "○ DESCONECTADO",
                color = if (connected) {
                    MaterialTheme.colors.primary
                } else {
                    MaterialTheme.colors.error
                }
            )

            Text(status, style = MaterialTheme.typography.body2)

            if (connected) {
                Text(
                    "Projeto: $projectPath",
                    style = MaterialTheme.typography.caption
                )
            }

            Divider(Modifier.padding(vertical = 12.dp))

            Text(
                "IMPORTAÇÃO E ANÁLISE DE PACOTES",
                style = MaterialTheme.typography.subtitle1
            )

            Button(
                onClick = {
                    zipPicker.launch(
                        arrayOf(
                            "application/zip",
                            "application/x-zip-compressed",
                            "application/octet-stream"
                        )
                    )
                },
                enabled = connected && !loading,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Selecionar pacote ZIP")
            }

            Text(
                "Compatível com pacotes de mods e traduções de GameCube e Wii U.",
                style = MaterialTheme.typography.caption
            )

            Divider(Modifier.padding(vertical = 10.dp))

            Button(
                onClick = {
                    val terms = Regex(
                        "\\b(ela|ele|filha|filho|princesa|principe|her|she|him|his|hers)\\b",
                        RegexOption.IGNORE_CASE
                    )

                    analysis = portuguese.mapIndexedNotNull { i, text ->
                        if (terms.containsMatchIn(text)) {
                            "Índice $i: $text"
                        } else null
                    }

                    status = "Análise local: ${analysis.size} candidatos."
                },
                enabled = portuguese.isNotEmpty()
            ) {
                Text("Analisar diálogos importados")
            }

            Divider(Modifier.padding(vertical = 10.dp))

            LazyColumn(
                modifier = Modifier.weight(1f)
            ) {
                item {
                    Text(
                        "SCRIPTS DO TERMUX (${scripts.size})",
                        style = MaterialTheme.typography.subtitle1
                    )
                }

                items(scripts) { script ->
                    Column(Modifier.padding(vertical = 5.dp)) {
                        Text(script.filename)
                        Text(
                            "Execução: bloqueada até validação",
                            style = MaterialTheme.typography.caption
                        )
                        Divider()
                    }
                }

                item {
                    Text(
                        "RELATÓRIOS (${reports.size})",
                        style = MaterialTheme.typography.subtitle1
                    )
                }

                items(reports) { item ->
                    TextButton(
                        onClick = { openReport(item) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(item.filename)
                            Text(
                                "${item.id} • ${item.size} bytes",
                                style = MaterialTheme.typography.caption
                            )
                        }
                    }
                    Divider()
                }

                item {
                    Text(
                        "ANÁLISE LOCAL (${analysis.size})",
                        style = MaterialTheme.typography.subtitle1
                    )
                }

                items(analysis) { line ->
                    Text(line, Modifier.padding(vertical = 5.dp))
                    Divider()
                }
            }
        }

        if (reportContent != null) {
            AlertDialog(
                onDismissRequest = { reportContent = null },
                title = { Text(reportTitle) },
                text = {
                    Text(
                        reportContent ?: "",
                        modifier = Modifier
                            .heightIn(max = 400.dp)
                            .verticalScroll(rememberScrollState())
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = { reportContent = null }
                    ) {
                        Text("Fechar")
                    }
                }
            )
        }
    }
}
