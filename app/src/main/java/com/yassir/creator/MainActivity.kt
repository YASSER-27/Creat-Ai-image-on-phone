package com.yassir.creator

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.compose.rememberAsyncImagePainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.random.Random

// ------------------------------------------------------
// بيانات وحالات التطبيق (Data Classes and Constants)
// ------------------------------------------------------

// معلومات الصورة الناتجة
data class GeneratedImage(val url: String, val sizeLabel: String)

// أحجام الصور المدعومة
val SIZE_MAP = mapOf(
    "SD (512x512)" to Pair(512, 512),
    "HD (768x768)" to Pair(768, 768),
    "FHD (1024x1024)" to Pair(1024, 1024)
)

// خيارات عدد الصور المراد توليدها
val GENERATION_COUNTS = listOf(1, 2, 4)


// معدلات الجودة والثيمات العشوائية
val STYLE_MODIFIERS_GROUPS = listOf(
    listOf("dynamic wide-angle shot", "low-angle perspective", "high-angle perspective", "close-up macro"),
    listOf("cinematic volumetric lighting", "soft studio lighting", "dramatic neon light", "sunset golden hour"),
    listOf("vibrant colors and detailed", "monochromatic moody atmosphere", "futuristic aesthetic", "minimalist and clean")
)
const val QUALITY_MODIFIERS = "professional photography, octane render, trending on artstation, ultra quality, 8k"

// ------------------------------------------------------
// دالة توليد الصورة (Network Call - يجب أن تكون في Background Thread)
// ------------------------------------------------------

// زيادة المهلة الزمنية إلى 180 ثانية لجميع أنواع الاتصال
val client = OkHttpClient.Builder()
    .callTimeout(180, TimeUnit.SECONDS)
    .readTimeout(180, TimeUnit.SECONDS)
    .writeTimeout(180, TimeUnit.SECONDS)
    .connectTimeout(180, TimeUnit.SECONDS)
    .build()

/**
 * دالة توليد صورة واحدة عبر Pollinations API
 * @return URL الصورة إذا نجح التوليد، أو null إذا فشل
 */
suspend fun generateSingleImage(prompt: String, sizeLabel: String): String? = withContext(Dispatchers.IO) {
    val (width, height) = SIZE_MAP[sizeLabel] ?: Pair(768, 768)

    // إنشاء متغيرات عشوائية للبرومبت
    val randomSeed = Random.nextLong(1000000, 9999999)
    val modifierParts = STYLE_MODIFIERS_GROUPS.map { it.random() }

    val uniquePrompt = "$prompt, ${modifierParts.joinToString(", ")}, $QUALITY_MODIFIERS, seed:$randomSeed"

    val url = "https://image.pollinations.ai/prompt/$uniquePrompt"
    Log.d("API_CALL", "URL: $url")

    val request = Request.Builder()
        .url(url)
        .build()

    try {
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) {
                // Pollinations API يقوم بإعادة التوجيه مباشرة إلى الصورة
                return@withContext response.request.url.toString()
            } else {
                Log.e("API_CALL", "API Error: ${response.code}")
                return@withContext null
            }
        }
    } catch (e: Exception) {
        // تسجيل الخطأ الفعلي (عادةً ما يكون SocketTimeoutException)
        Log.e("API_CALL", "Network/Timeout Error: ${e.message} - Type: ${e.javaClass.simpleName}")
        return@withContext null
    }
}

// ------------------------------------------------------
// دالة حفظ الصورة في المعرض (Gallery)
// ------------------------------------------------------

fun saveImageToGallery(context: Context, url: String, sizeLabel: String) {
    val activity = context as? ComponentActivity ?: run {
        Log.e("SAVE_IMAGE", "Context is not an Activity.")
        return
    }

    activity.lifecycleScope.launch(Dispatchers.IO) {
        try {
            // 1. تحميل الصورة كـ Bytes
            val request = Request.Builder().url(url).build()
            val response = client.newCall(request).execute()
            val imageBytes = response.body?.bytes()

            if (imageBytes == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "فشل تحميل بيانات الصورة.", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            // 2. تحويل الـ Bytes إلى Bitmap
            val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)

            // 3. إعداد البيانات الوصفية (Metadata)
            val timestamp = System.currentTimeMillis()
            val displayName = "AI_${sizeLabel.replace(" ", "_")}_$timestamp.png"

            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + File.separator + "YassirAIImages")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }

            // 4. حفظ الصورة في المعرض
            val resolver = context.contentResolver
            var imageUri: Uri? = null
            var outputStream: OutputStream? = null

            try {
                imageUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                if (imageUri != null) {
                    outputStream = resolver.openOutputStream(imageUri)
                    if (outputStream != null) {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        contentValues.clear()
                        contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        resolver.update(imageUri, contentValues, null, null)
                    }

                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "تم حفظ الصورة في المعرض!", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e("SAVE_IMAGE", "Error saving image: ${e.message}")
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "فشل حفظ الصورة: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                outputStream?.close()
            }
        } catch (e: Exception) {
            Log.e("SAVE_IMAGE", "Unexpected error during image saving process: ${e.message}")
        }
    }
}


// ------------------------------------------------------
// فئة النشاط الرئيسي (MainActivity)
// ------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFBB86FC),
                onPrimary = Color.Black,
                secondary = Color(0xFF03DAC5),
                background = Color(0xFF121212),
                surface = Color(0xFF121212),
                onBackground = Color.White,
                onSurface = Color.White
            )) {
                AIScreen()
            }
        }
    }
}

// ------------------------------------------------------
// مكونات الواجهة الرسومية (Jetpack Compose)
// ------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIScreen() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    // الحالات المتغيرة
    var prompt by remember { mutableStateOf("") }

    // 💡 تم تعيين القيمة الافتراضية إلى FHD
    var selectedSize by remember { mutableStateOf(SIZE_MAP.keys.last()) }

    // 💡 إضافة حالة لعدد الصور الافتراضي (4)
    var selectedCount by remember { mutableStateOf(GENERATION_COUNTS.last()) }

    var isLoading by remember { mutableStateOf(false) }
    var currentProgress by remember { mutableStateOf(0) }
    val generatedImages = remember { mutableStateListOf<GeneratedImage>() }

    // حالة الإذن (Permissions)
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { isGranted: Boolean ->
            if (isGranted) {
                Toast.makeText(context, "تم منح إذن التخزين.", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "الرجاء منح إذن التخزين لحفظ الصور.", Toast.LENGTH_LONG).show()
            }
        }
    )

    fun startGeneration() {
        if (prompt.isBlank()) {
            Toast.makeText(context, "الرجاء إدخال وصف للصورة أولاً!", Toast.LENGTH_SHORT).show()
            return
        }

        generatedImages.clear()
        isLoading = true
        currentProgress = 0

        coroutineScope.launch {
            // 💡 استخدام العدد المختار من القائمة
            val count = selectedCount
            for (i in 1..count) {
                currentProgress = i
                val resultUrl = generateSingleImage(prompt, selectedSize)

                if (resultUrl != null) {
                    generatedImages.add(GeneratedImage(resultUrl, selectedSize))
                } else {
                    Toast.makeText(context, "فشل توليد الصورة رقم $i. السبب: مهلة أو خطأ في الشبكة.", Toast.LENGTH_LONG).show()
                    break
                }
            }
            isLoading = false
            currentProgress = 0
            if (generatedImages.isNotEmpty()) {
                Toast.makeText(context, "تم توليد ${generatedImages.size} صورة بنجاح!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // هيكل الشاشة الرئيسي
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("✨ AI Creator [YASSER]", color = Color(0xFFBB86FC)) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1F1F1F))
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF121212))
                .padding(paddingValues)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {

            // 1. حقل الإدخال
            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                label = { Text("الوصف التفصيلي للصورة...") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFF00A388),
                    unfocusedBorderColor = Color.Gray,
                    cursorColor = Color.White
                )
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // 2. قائمة الحجم المنسدلة
                SizeDropdown(
                    options = SIZE_MAP.keys.toList(),
                    selected = selectedSize,
                    onSelect = { selectedSize = it }
                )

                // 💡 3. قائمة عدد الصور المنسدلة
                CountDropdown(
                    options = GENERATION_COUNTS,
                    selected = selectedCount,
                    onSelect = { selectedCount = it }
                )

                // 4. زر التوليد
                Button(
                    onClick = { startGeneration() },
                    enabled = !isLoading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF00A388),
                        disabledContainerColor = Color(0xFF00A388).copy(alpha = 0.5f)
                    ),
                    modifier = Modifier
                        .height(50.dp)
                        .padding(start = 8.dp)
                        .weight(1f)
                ) {
                    Text(
                        // 💡 تحديث رسالة التحميل لتعكس العدد المختار
                        text = if (isLoading) "جاري التوليد (${currentProgress}/${selectedCount})" else "🎨 توليد ${selectedCount} صور",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 5. عرض الصور
            ImageGallery(
                images = generatedImages,
                isLoading = isLoading,
                onImageClick = { image ->
                    val permissionCheck = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                    } else {
                        true
                    }

                    if (permissionCheck) {
                        saveImageToGallery(context, image.url, image.sizeLabel)
                    } else {
                        permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SizeDropdown(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = Modifier.width(150.dp)
    ) {
        OutlinedTextField(
            value = selected,
            onValueChange = {},
            readOnly = true,
            label = { Text("الحجم") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color(0xFFBB86FC),
                unfocusedBorderColor = Color.Gray
            ),
            textStyle = LocalTextStyle.current.copy(textAlign = TextAlign.Center)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { selectionOption ->
                DropdownMenuItem(
                    text = { Text(selectionOption) },
                    onClick = {
                        onSelect(selectionOption)
                        expanded = false
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CountDropdown(options: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = Modifier.width(100.dp)
    ) {
        OutlinedTextField(
            // تحويل الرقم إلى نص للعرض
            value = selected.toString(),
            onValueChange = {},
            readOnly = true,
            label = { Text("العدد") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor().padding(end = 4.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color(0xFFDDD7E7),
                unfocusedBorderColor = Color.Gray
            ),
            textStyle = LocalTextStyle.current.copy(textAlign = TextAlign.Center)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { selectionOption ->
                DropdownMenuItem(
                    // تحويل الرقم إلى نص للعرض
                    text = { Text(selectionOption.toString()) },
                    onClick = {
                        onSelect(selectionOption)
                        expanded = false
                    }
                )
            }
        }
    }
}


@Composable
fun ImageGallery(images: List<GeneratedImage>, isLoading: Boolean, onImageClick: (GeneratedImage) -> Unit) {
    if (isLoading) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = Color(0xFF00A388))
        }
    } else if (images.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "أدخل الوصف واضغط 'توليد' للبدء...",
                fontSize = 18.sp,
                color = Color.Gray,
                textAlign = TextAlign.Center
            )
        }
    } else {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(images) { image ->
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onImageClick(image) }
                ) {
                    Image(
                        painter = rememberAsyncImagePainter(image.url),
                        contentDescription = "Generated Image",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Button(
                        onClick = { onImageClick(image) },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .height(30.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFBB86FC).copy(alpha = 0.8f))
                    ) {
                        Text("حفظ", fontSize = 12.sp, color = Color.Black)
                    }
                }
            }
        }
    }
}