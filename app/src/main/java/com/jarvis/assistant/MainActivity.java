package com.jarvis.assistant;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

public class MainActivity extends Activity {
    private static final int AUDIO_PERMISSION_REQUEST = 41;
    private static final String KEY_ALIAS = "jarvis_gemini_key";
    private static final String PREFS_NAME = "jarvis_secure_settings";
    private static final String GEMINI_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent";

    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private final List<JSONObject> conversation = new ArrayList<>();
    private LinearLayout messages;
    private ScrollView scrollView;
    private EditText messageInput;
    private SpeechRecognizer speechRecognizer;
    private TextToSpeech textToSpeech;
    private boolean textToSpeechInitialized;
    private boolean textToSpeechReady;
    private String pendingSpeech;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildScreen();
        initializeTextToSpeech();
        addMessage("Jarvis", "Привет! Нажми на микрофон или напиши сообщение. "
                + "Например: «открой карты», «позвони +7…» или «смс +7… Привет».");
        if (loadApiKey() == null) {
            showApiKeyDialog();
        }
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(16, 12, 16, 12);
        root.setBackgroundColor(0xFFF4F6F7);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Jarvis");
        title.setTextSize(24);
        title.setTextColor(0xFF263238);
        title.setTypeface(null, 1);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        Button settings = new Button(this);
        settings.setText("Ключ ИИ");
        settings.setOnClickListener(view -> showApiKeyDialog());
        header.addView(settings);

        Button testVoice = new Button(this);
        testVoice.setText("🔊 Проверить");
        testVoice.setOnClickListener(view -> speakReply(
                "Привет! Я Jarvis. Теперь я могу говорить с тобой."));
        header.addView(testVoice);
        root.addView(header);

        scrollView = new ScrollView(this);
        messages = new LinearLayout(this);
        messages.setOrientation(LinearLayout.VERTICAL);
        messages.setPadding(0, 8, 0, 8);
        scrollView.addView(messages);
        root.addView(scrollView, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        messageInput = new EditText(this);
        messageInput.setHint("Скажи или напиши Jarvis…");
        messageInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        messageInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        messageInput.setMaxLines(4);
        controls.addView(messageInput, new LinearLayout.LayoutParams(0, -2, 1));

        Button microphone = new Button(this);
        microphone.setText("🎙");
        microphone.setContentDescription("Голосовой ввод");
        microphone.setOnClickListener(view -> startVoiceInput());
        controls.addView(microphone);

        Button send = new Button(this);
        send.setText("Отправить");
        send.setOnClickListener(view -> sendMessage());
        controls.addView(send);
        root.addView(controls);
        setContentView(root);
    }

    private void addMessage(String speaker, String text) {
        TextView bubble = new TextView(this);
        bubble.setText(speaker + ": " + text);
        bubble.setTextSize(16);
        bubble.setTextColor(0xFF263238);
        bubble.setPadding(14, 10, 14, 10);
        bubble.setBackgroundColor("Jarvis".equals(speaker) ? 0xFFE1E9EC : 0xFFFFFFFF);
        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, 5, 0, 5);
        messages.addView(bubble, params);
        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
    }

    private void initializeTextToSpeech() {
        textToSpeech = new TextToSpeech(this, status -> {
            textToSpeechInitialized = true;
            if (status != TextToSpeech.SUCCESS) {
                textToSpeechReady = false;
                pendingSpeech = null;
                runOnUiThread(() -> addMessage("Jarvis", "Синтез речи Android не запустился. "
                        + "Установи или включи приложение «Синтез речи Google» в настройках телефона."));
                return;
            }

            int languageStatus = textToSpeech.setLanguage(Locale.forLanguageTag("ru-RU"));
            if (languageStatus == TextToSpeech.LANG_MISSING_DATA
                    || languageStatus == TextToSpeech.LANG_NOT_SUPPORTED) {
                textToSpeechReady = false;
                pendingSpeech = null;
                runOnUiThread(() -> addMessage("Jarvis", "На телефоне нет русского голоса. "
                        + "Установи голосовые данные русского языка в настройках синтеза речи."));
                return;
            }

            textToSpeech.setSpeechRate(1.0f);
            textToSpeech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) { }

                @Override
                public void onDone(String utteranceId) { }

                @Override
                public void onError(String utteranceId) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this,
                            "Не удалось воспроизвести речь. Проверь громкость и голосовой движок.",
                            Toast.LENGTH_LONG).show());
                }
            });
            textToSpeechReady = true;
            if (pendingSpeech != null) {
                String text = pendingSpeech;
                pendingSpeech = null;
                speakReply(text);
            }
        });
    }

    private void reply(String text) {
        addMessage("Jarvis", text);
        speakReply(text);
    }

    private void speakReply(String text) {
        if (!textToSpeechInitialized) {
            pendingSpeech = text;
            return;
        }
        if (!textToSpeechReady || textToSpeech == null) {
            Toast.makeText(this, "Установи русский голос в настройках синтеза речи Android.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        int result = textToSpeech.speak(text, TextToSpeech.QUEUE_FLUSH,
                null, "jarvis-" + System.nanoTime());
        if (result == TextToSpeech.ERROR) {
            Toast.makeText(this, "Не удалось запустить голос. Проверь синтез речи в настройках.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void sendMessage() {
        String text = messageInput.getText().toString().trim();
        if (text.isEmpty()) {
            return;
        }
        messageInput.setText("");
        addMessage("Ты", text);
        if (handleDeviceCommand(text)) {
            return;
        }

        String apiKey = loadApiKey();
        if (apiKey == null || apiKey.isEmpty()) {
            reply("Сначала добавь ключ Gemini через кнопку «Ключ ИИ».");
            showApiKeyDialog();
            return;
        }

        networkExecutor.execute(() -> {
            try {
                String answer = askGemini(apiKey, text);
                runOnUiThread(() -> reply(answer));
            } catch (Exception exception) {
                runOnUiThread(() -> reply(
                        "Не удалось получить ответ от ИИ: " + exception.getMessage()));
            }
        });
    }

    private boolean handleDeviceCommand(String text) {
        Matcher searchMatcher = Pattern.compile(
                "^(?:найди|поищи)\\s+(?:в\\s+)?(?:интернете|сети)\\s+(.+)$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        if (searchMatcher.matches()) {
            String query = Uri.encode(searchMatcher.group(1).trim());
            Intent searchIntent = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=" + query));
            if (searchIntent.resolveActivity(getPackageManager()) != null) {
                startActivity(searchIntent);
                reply("Открыл результаты поиска в браузере.");
            } else {
                reply("Не удалось открыть браузер на этом устройстве.");
            }
            return true;
        }

        Matcher callMatcher = Pattern.compile(
                "^(?:позвони|набери|вызови)\\s+([+0-9][+0-9()\\- ]{4,})$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        if (callMatcher.matches()) {
            String number = callMatcher.group(1).replaceAll("[^+0-9]", "");
            startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + number)));
            reply("Открыл набор номера. Подтверди звонок в приложении телефона.");
            return true;
        }

        Matcher smsMatcher = Pattern.compile(
                "^(?:смс|sms|напиши сообщение)\\s+([+0-9][+0-9()\\- ]{4,})\\s+(.+)$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        if (smsMatcher.matches()) {
            String number = smsMatcher.group(1).replaceAll("[^+0-9]", "");
            Intent intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + number));
            intent.putExtra("sms_body", smsMatcher.group(2));
            startActivity(intent);
            reply("Открыл SMS с черновиком. Проверь и отправь его сам.");
            return true;
        }

        Matcher appMatcher = Pattern.compile(
                "^(?:открой|запусти)\\s+(.+)$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        if (appMatcher.matches()) {
            String requestedName = appMatcher.group(1).trim().toLowerCase(new Locale("ru", "RU"));
            Intent query = new Intent(Intent.ACTION_MAIN);
            query.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> apps = getPackageManager().queryIntentActivities(query, 0);
            for (ResolveInfo app : apps) {
                String label = app.loadLabel(getPackageManager()).toString()
                        .toLowerCase(new Locale("ru", "RU"));
                if (label.equals(requestedName) || label.contains(requestedName)) {
                    Intent launch = new Intent(Intent.ACTION_MAIN);
                    launch.addCategory(Intent.CATEGORY_LAUNCHER);
                    launch.setClassName(app.activityInfo.packageName, app.activityInfo.name);
                    startActivity(launch);
                    reply("Открываю приложение «" + app.loadLabel(getPackageManager()) + "».");
                    return true;
                }
            }
            reply("Не нашёл приложение «" + appMatcher.group(1) + "».");
            return true;
        }
        return false;
    }

    private String askGemini(String apiKey, String userText) throws Exception {
        JSONObject userPart = new JSONObject().put("text", userText);
        JSONObject userMessage = new JSONObject()
                .put("role", "user")
                .put("parts", new JSONArray().put(userPart));
        while (conversation.size() >= 10) {
            conversation.remove(0);
            if (!conversation.isEmpty()) {
                conversation.remove(0);
            }
        }
        conversation.add(userMessage);

        JSONObject systemInstruction = new JSONObject().put("parts", new JSONArray().put(
                new JSONObject().put("text", "Ты Jarvis, краткий и вежливый русскоязычный помощник. "
                        + "Не утверждай, что выполнил звонок или отправил SMS: приложение только "
                        + "открывает системный экран для проверки и подтверждения пользователем.")));
        JSONObject requestBody = new JSONObject()
                .put("systemInstruction", systemInstruction)
                .put("contents", new JSONArray(conversation));

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(GEMINI_URL).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("x-goog-api-key", apiKey);
            byte[] body = requestBody.toString().getBytes(StandardCharsets.UTF_8);
            try (java.io.OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }

            int status = connection.getResponseCode();
            InputStream responseStream = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String responseText = readResponse(responseStream);
            JSONObject response = new JSONObject(responseText);
            if (status < 200 || status >= 300) {
                String detail = response.optJSONObject("error") == null
                        ? "HTTP " + status
                        : response.getJSONObject("error").optString("message", "HTTP " + status);
                throw new IllegalStateException(detail);
            }

            JSONArray candidates = response.getJSONArray("candidates");
            JSONArray parts = candidates.getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts");
            StringBuilder answer = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                String partText = parts.getJSONObject(i).optString("text", "");
                if (!partText.isEmpty()) {
                    if (answer.length() > 0) {
                        answer.append('\n');
                    }
                    answer.append(partText);
                }
            }
            if (answer.length() == 0) {
                throw new IllegalStateException("ИИ вернул пустой ответ.");
            }
            conversation.add(new JSONObject()
                    .put("role", "model")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", answer.toString()))));
            return answer.toString();
        } catch (Exception exception) {
            if (!conversation.isEmpty()
                    && "user".equals(conversation.get(conversation.size() - 1).optString("role"))) {
                conversation.remove(conversation.size() - 1);
            }
            throw exception;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private String readResponse(InputStream stream) throws Exception {
        if (stream == null) {
            return "{}";
        }
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line);
            }
        }
        return text.toString();
    }

    private void startVoiceInput() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO_PERMISSION_REQUEST);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "На устройстве нет службы распознавания речи.", Toast.LENGTH_LONG).show();
            return;
        }
        if (speechRecognizer != null) {
            speechRecognizer.destroy();
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
        speechRecognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) { }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float rmsdB) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onEvent(int eventType, Bundle params) { }
            @Override public void onPartialResults(Bundle partialResults) { }

            @Override
            public void onError(int error) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "Не удалось распознать речь. Попробуй ещё раз.", Toast.LENGTH_SHORT).show());
            }

            @Override
            public void onResults(Bundle results) {
                ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches != null && !matches.isEmpty()) {
                    runOnUiThread(() -> {
                        messageInput.setText(matches.get(0));
                        sendMessage();
                    });
                }
            }
        });

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU");
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU");
        speechRecognizer.startListening(intent);
        Toast.makeText(this, "Слушаю…", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == AUDIO_PERMISSION_REQUEST && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoiceInput();
        }
    }

    private void showApiKeyDialog() {
        EditText keyInput = new EditText(this);
        keyInput.setHint("Gemini API key");
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        String existingKey = loadApiKey();
        if (existingKey != null) {
            keyInput.setText(existingKey);
            keyInput.setSelection(existingKey.length());
        }
        new AlertDialog.Builder(this)
                .setTitle("Ключ Gemini")
                .setMessage("Создай личный API-ключ в Google AI Studio. Ключ хранится на этом телефоне в зашифрованном виде.")
                .setView(keyInput)
                .setPositiveButton("Сохранить", (dialog, which) -> {
                    String key = keyInput.getText().toString().trim();
                    if (key.isEmpty()) {
                        Toast.makeText(this, "Ключ не может быть пустым.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        saveApiKey(key);
                        Toast.makeText(this, "Ключ сохранён на устройстве.", Toast.LENGTH_SHORT).show();
                    } catch (Exception exception) {
                        Toast.makeText(this, "Не удалось безопасно сохранить ключ.", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Позже", null)
                .show();
    }

    private String loadApiKey() {
        String stored = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString("encrypted_key", null);
        if (stored == null) {
            return null;
        }
        try {
            byte[] encrypted = Base64.decode(stored, Base64.NO_WRAP);
            byte[] iv = new byte[12];
            byte[] ciphertext = new byte[encrypted.length - iv.length];
            System.arraycopy(encrypted, 0, iv, 0, iv.length);
            System.arraycopy(encrypted, iv.length, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateEncryptionKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception exception) {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().remove("encrypted_key").apply();
            return null;
        }
    }

    private void saveApiKey(String apiKey) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateEncryptionKey());
        byte[] iv = cipher.getIV();
        byte[] ciphertext = cipher.doFinal(apiKey.getBytes(StandardCharsets.UTF_8));
        byte[] encrypted = new byte[iv.length + ciphertext.length];
        System.arraycopy(iv, 0, encrypted, 0, iv.length);
        System.arraycopy(ciphertext, 0, encrypted, iv.length, ciphertext.length);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString("encrypted_key", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .apply();
    }

    private SecretKey getOrCreateEncryptionKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            return ((SecretKey) keyStore.getKey(KEY_ALIAS, null));
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    @Override
    protected void onDestroy() {
        if (speechRecognizer != null) {
            speechRecognizer.destroy();
        }
        if (textToSpeech != null) {
            textToSpeech.shutdown();
        }
        networkExecutor.shutdownNow();
        super.onDestroy();
    }
}
