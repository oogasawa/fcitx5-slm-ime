// Copied from plugin-kana-kanji of Turing-workflow-plugins (https://github.com/scivicslab/Turing-workflow-plugins),
// commit 5fabd30, the version that made the training pairs of the releases (Apache License 2.0, the same author).
// Only the package, ActionResult (now in this package), the headers for a GPU broker (sent only when the system
// property pairs.background is true) and the URL and the model (arguments of the constructor, with no default
// address or model) were changed. For read-kanji, the lines per request, max_tokens and a check that the bunsetsu
// marks stay where they were and the reading has no kanji became arguments of a second constructor; the first constructor keeps the old values.
package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A plain object that calls a vLLM server through the OpenAI-compatible chat completions API. Running it as an actor is
 * the business of whoever uses it; being an actor is not a property of this class.
 *
 * <p>Provides two-step kana-kanji pair generation:</p>
 * <ol>
 *   <li>{@code segment} - Step 1: merge OCR fragments into bunsetsu-segmented sentences</li>
 *   <li>{@code toHiragana} - Step 2: convert bunsetsu-segmented kanji text to hiragana</li>
 * </ol>
 *
 * <p>Supported actions:</p>
 * <ul>
 *   <li>{@code segment} - Step 1: segment OCR text into bunsetsu</li>
 *   <li>{@code toHiragana} - Step 2: convert segmented text to hiragana</li>
 * </ul>
 *
 * <p>{@link ChunkMaker} makes one for each chunk. Each call sends HTTP requests and waits for the answer, so a call
 * takes as long as the model needs. The object keeps only the URL and the model name, so it is safe to use from
 * several threads. The methods do not throw for a failing server; they return an {@link ActionResult} with
 * {@code success} false. For example, {@code segment} turns the OCR fragments {@code 巾級数という} and
 * {@code ものは} into the line {@code 巾級数と|いうものは}, and {@code toHiragana} turns that into
 * {@code べききゅうすうと|いうものは TAB 巾級数と|いうものは}.
 */
public class VllmClient {

    /** Logger of this class; it receives every request and the counts of the lines handled. */
    private static final Logger logger = Logger.getLogger(VllmClient.class.getName());
    /**
     * The longest time one request to the server may take, from sending to the end of the answer.
     *
     * <p>The unit is time. A smaller value makes slow answers of a busy server fail; a larger value makes a hanging
     * server block a maker for longer. Chosen by hand; no measurement is recorded.
     */
    private static final Duration TIMEOUT = Duration.ofMinutes(10);

    /**
     * The prompt of step 1, in Japanese: merge the OCR fragments of a page into sentences and cut them into
     * bunsetsu with {@code |}. {@code %s} is replaced by the OCR text. The prompt starts with {@code /no_think}
     * to turn off the thinking of the model.
     */
    private static final String SEGMENT_PROMPT = """
            /no_think
            以下は専門書の1ページ分のOCRテキストです。視覚的な改行で断片化されています。

            手順：
            1. 断片を結合して意味のある文・句にまとめる
            2. 各文・句を文節単位で | で区切る
            3. ページ番号のみの行は除外する

            文節とは、自立語（名詞・動詞・形容詞など）1つと、それに続く付属語（助詞・助動詞）をまとめた単位です。
            「ね」を入れて切れるところが文節の切れ目です。単語ごとに切ってはいけません。

            出力形式（1文・句につき1行）：
            漢字文（文節を|で区切る）

            例：
            巾級数と|いうものは|この|種の|一般的な|方法の|一つで

            ルール：
            - 助詞・助動詞・句読点だけの区切りを作らない。前の文節に付ける（「現代の」「フォントでも、」）
            - 複合語は分けない（「変数宣言記号」は1つ）
            - 数式・アルファベット・数字・英語はそのまま残す
            - 説明・コメント不要。出力行のみ

            OCRテキスト:
            %s""";

    /**
     * The prompt of step 2, in Japanese: write the reading in hiragana of each line of bunsetsu, the same number of
     * {@code |} on both sides, a tab between the reading and the text. {@code %s} is replaced by the lines.
     */
    private static final String HIRAGANA_PROMPT = """
            /no_think
            以下は文節で区切られた日本語テキストです（文節の区切りは|）。
            各行について、漢字をひらがなに変換した読みを付けて出力してください。

            出力形式（1行につき1行）：
            ひらがな読み（文節を|で区切る）\t漢字文（文節を|で区切る）

            例（入力）：
            巾級数と|いうものは|この|種の|一般的な|方法の|一つで

            例（出力）：
            べききゅうすうと|いうものは|この|しゅの|いっぱんてきな|ほうほうの|ひとつで\t巾級数と|いうものは|この|種の|一般的な|方法の|一つで

            ルール：
            - 区切りの | は、入力と同じ位置に、同じ数だけ置く。増やしたり減らしたりしない
            - 左（ひらがな読み）と右（漢字文）の | の数は同じにする
            - 数式・アルファベット・数字・英語はひらがな読みなしでそのまま右側に残す
            - ひらがな・カタカナはそのままひらがなに変換する
            - 助詞の「は」「へ」「を」は発音（わ／え／お）ではなく表記どおり「は」「へ」「を」と書く
            - 説明・コメント不要。出力行のみ

            入力テキスト:
            %s""";

    /**
     * The number of lines whose readings are asked in one request.
     *
     * <p>The unit is lines. A larger value makes fewer requests, but a longer answer in which the model is more
     * likely to leave a line out or to change one; a smaller value makes more requests. Chosen by hand; no
     * measurement is recorded.
     */
    private static final int BATCH_SIZE = 20;
    /** The most tokens the model may write in one answer, for the first constructor. */
    private static final int MAX_TOKENS = 8192;
    /**
     * The number of times a line whose reading was not acceptable is asked again, one line at a time.
     *
     * <p>The unit is requests. A larger value gives more lines a reading at the cost of more requests; a smaller
     * value drops more lines. Chosen by hand; no measurement is recorded.
     */
    private static final int MAX_LINE_RETRIES = 2;

    /** The chat completions URL of the server. */
    private final String vllmUrl;
    /** The name of the model that the server serves. */
    private final String model;
    /** The number of lines whose readings are asked in one request. */
    private final int batchSize;
    /** The most tokens the model may write in one answer. */
    private final int maxTokens;
    /**
     * Whether a line is accepted only when the text the model writes back has its {@code |} marks where the input has
     * them, and the reading has no kanji. When false, only the number of marks must be the same, and a reading with
     * a hiragana is accepted even if it is the text itself.
     */
    private final boolean strict;

    /**
     * Makes a client for one server.
     *
     * @param url the chat completions URL of an OpenAI-compatible server
     * @param model the model that server serves; neither has a default, because a server address is the business of
     *              whoever runs the program
     * @throws IllegalArgumentException when one of them is missing
     */
    public VllmClient(String url, String model) {
        this(url, model, BATCH_SIZE, MAX_TOKENS, false);
    }

    /**
     * Makes a client for one server, with the size of the requests given.
     *
     * <p>For example, {@code read-kanji} asks 10 lines at a time with at most 2,048 tokens in an answer, so that a
     * model that handles only 4,096 tokens of input and output can answer, and it needs the marks where they were, so
     * that bunsetsu n of the reading is bunsetsu n of the text of the benchmark, and a reading without kanji, because
     * a model may write the text itself, which has hiragana too, in the place of the reading.
     *
     * @param url the chat completions URL of an OpenAI-compatible server
     * @param model the model that server serves
     * @param batchSize the number of lines whose readings are asked in one request; at least 1
     * @param maxTokens the most tokens the model may write in one answer; at least 1
     * @param strict true if a line is accepted only when the text written back has its {@code |} marks at the same
     *               places as the input line and the reading has no kanji
     * @throws IllegalArgumentException when the URL or the model is missing, or a number is below 1
     */
    public VllmClient(String url, String model, int batchSize, int maxTokens, boolean strict) {
        if (batchSize < 1 || maxTokens < 1) {
            throw new IllegalArgumentException("batch size and max tokens must be at least 1: " + batchSize + ", "
                    + maxTokens);
        }
        this.batchSize = batchSize;
        this.maxTokens = maxTokens;
        this.strict = strict;
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("URL is required");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Model name is required");
        }
        this.vllmUrl = url;
        this.model = model;
    }

    /**
     * Sends one prompt to the server and returns the answer of the model.
     *
     * <p>It sends one HTTP request that waits up to {@link #TIMEOUT}, and writes the URL and the start of the body to
     * the log. If the system property {@code pairs.background} is true, it adds the headers with which a GPU broker
     * queues the request behind interactive requests.
     *
     * @param prompt the text to send as the user message
     * @return the content of the first answer, without the white space around it
     * @throws RuntimeException if the server does not answer with status 200, or the answer has no content
     * @throws Exception if the request cannot be sent, times out, or is interrupted
     */
    private String callVllm(String prompt) throws Exception {
        String body = """
                {
                    "model": %s,
                    "messages": [{"role": "user", "content": %s}],
                    "max_tokens": %d,
                    "temperature": 0.0,
                    "chat_template_kwargs": {"enable_thinking": false}
                }
                """.formatted(jsonEscape(model), jsonEscape(prompt), maxTokens);

        logger.info("vLLM request URL: " + vllmUrl);
        logger.info("vLLM request body (first 500 chars): " + body.substring(0, Math.min(500, body.length())));

        HttpClient client = HttpClient.newBuilder()
                .version(java.net.http.HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(vllmUrl))
                .header("Content-Type", "application/json; charset=utf-8")
                .timeout(TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(body, java.nio.charset.StandardCharsets.UTF_8));
        if (Boolean.getBoolean("pairs.background")) {
            // Bulk generation: a GPU broker (quarkus-gpu-broker) queues this behind interactive requests, and tells
            // who is asking. A vLLM server ignores the headers.
            builder.header("X-Job-Priority", "background").header("X-Submitter-Id", "kana-kanji-pairs");
        }
        HttpRequest request = builder.build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != 200) {
            throw new RuntimeException("HTTP " + response.statusCode() + ": " + response.body());
        }

        return extractContent(response.body());
    }

    /**
     * Tells whether a text has a hiragana.
     *
     * @param text the text
     * @return true if some character is in U+3041 to U+3096
     */
    private static boolean containsHiragana(String text) {
        for (char c : text.toCharArray()) {
            if (c >= '\u3041' && c <= '\u3096') return true;
        }
        return false;
    }

    /**
     * Tells whether a text has a kanji.
     *
     * @param text the text
     * @return true if some character is a CJK ideograph (basic block or extension A) or the iteration mark 々
     */
    private static boolean containsKanji(String text) {
        for (char c : text.toCharArray()) {
            if ((c >= '\u4E00' && c <= '\u9FFF') || (c >= '\u3400' && c <= '\u4DBF') || c == '\u3005') {
                return true;
            }
        }
        return false;
    }

    /**
     * Tells whether a text has a hiragana, a katakana or a kanji.
     *
     * @param text the text
     * @return true if some character is hiragana, katakana, or a CJK ideograph (basic block or extension A)
     */
    private static boolean containsJapanese(String text) {
        for (char c : text.toCharArray()) {
            if ((c >= '\u3041' && c <= '\u3096') // hiragana
                    || (c >= '\u30A1' && c <= '\u30F6') // katakana
                    || (c >= '\u4E00' && c <= '\u9FFF') // CJK unified ideographs
                    || (c >= '\u3400' && c <= '\u4DBF')) { // CJK extension A
                return true;
            }
        }
        return false;
    }

    /**
     * Reads {@code choices[0].message.content} of a chat completions answer.
     *
     * @param jsonBody the body of the answer
     * @return the content with the escapes of JSON decoded, without the white space around it; empty when the content
     *         is {@code null} or not a string
     * @throws RuntimeException when the body has no {@code content}
     */
    static String extractContent(String jsonBody) {
        int contentIdx = jsonBody.lastIndexOf("\"content\":");
        if (contentIdx < 0) {
            throw new RuntimeException("No content field in response: " + jsonBody.substring(0, Math.min(200, jsonBody.length())));
        }
        int n = jsonBody.length();
        int i = contentIdx + 10;
        while (i < n && Character.isWhitespace(jsonBody.charAt(i))) {
            i++;
        }
        if (i >= n || jsonBody.charAt(i) != '"') {
            return "";
        }
        i++;

        StringBuilder sb = new StringBuilder();
        while (i < n) {
            char c = jsonBody.charAt(i);
            if (c == '"') break;
            if (c == '\\' && i + 1 < n) {
                char next = jsonBody.charAt(i + 1);
                i += 2;
                switch (next) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case '/' -> sb.append('/');
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case 'u' -> {
                        int code = i + 4 <= n ? hex4(jsonBody, i) : -1;
                        if (code >= 0) {
                            sb.append((char) code);
                            i += 4;
                        } else {
                            sb.append("\\u");
                        }
                    }
                    default -> sb.append('\\').append(next);
                }
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString().strip();
    }

    /**
     * Asks once more, one line at a time, for the lines that were split into words (a segment of only particles
     * or punctuation). A line that is still split that way is kept, so the page is not lost.
     *
     * <p>It sends one request for each such line; a request that fails leaves the line as it was.
     *
     * @param response the lines of step 1, separated by line feeds
     * @return the lines, with the lines that could be segmented again replaced, joined by line feeds
     */
    private String fixLoneParticles(String response) {
        List<String> fixed = new ArrayList<>();
        for (String line : response.lines().toList()) {
            if (!BunsetsuCheck.hasLoneParticle(line)) {
                fixed.add(line);
                continue;
            }
            String again = line;
            try {
                String reply = callVllm(SEGMENT_PROMPT.formatted(line.replace("|", "")));
                List<String> replyLines = reply.lines().map(String::strip).filter(l -> !l.isBlank()).toList();
                if (replyLines.size() == 1 && !BunsetsuCheck.hasLoneParticle(replyLines.get(0))) {
                    again = replyLines.get(0);
                } else {
                    logger.info("Kept a line split into words: " + line);
                }
            } catch (Exception e) {
                logger.log(Level.WARNING, "vLLM call failed (re-segment), keeping the line", e);
            }
            fixed.add(again);
        }
        return String.join("\n", fixed);
    }

    /**
     * Reads four hexadecimal digits.
     *
     * @param text the text; it must have four characters from {@code from}
     * @param from the index of the first digit
     * @return the value of the four digits, or -1 when they are not all hexadecimal digits
     */
    private static int hex4(String text, int from) {
        int value = 0;
        for (int k = from; k < from + 4; k++) {
            int digit = Character.digit(text.charAt(k), 16);
            if (digit < 0) {
                return -1;
            }
            value = value * 16 + digit;
        }
        return value;
    }

    /**
     * Checks whether a response line is acceptable for the given input line.
     * Lines with Japanese kanji must have a hiragana reading in the left column, and the right column must be the
     * input line itself (a rewritten line is not accepted); a reply of more than two columns is not accepted either.
     * Purely ASCII/numeric lines are always acceptable.
     *
     * @param inputLine the line that was sent to the model
     * @param responseLine the line the model wrote for it
     * @return true if the response line can be used as the pair of the input line
     */
    private boolean isAcceptable(String inputLine, String responseLine) {
        if (!containsJapanese(inputLine)) {
            return true; // No Japanese → no reading required
        }
        if (responseLine.isBlank() || !responseLine.contains("\t")) {
            return false;
        }
        String[] columns = responseLine.split("\t", -1);
        if (columns.length != 2) {
            return false; // A third column (or more) is not a pair
        }
        if (strict && (!withoutSpaces(columns[1]).equals(withoutSpaces(inputLine)) || containsKanji(columns[0]))) {
            return false;
        }
        return containsHiragana(columns[0]) && BunsetsuCheck.sameBoundaryCount(columns[0], columns[1])
                && withoutMarks(columns[1]).equals(withoutMarks(inputLine));
    }

    /**
     * Removes white space and the phrase boundary marks, to tell whether two lines are the same text.
     *
     * @param line the line
     * @return the line without white space and without {@code |}
     */
    private static String withoutMarks(String line) {
        return line.replaceAll("[\\s|]", "");
    }

    /**
     * Removes white space, to tell whether two lines are the same text with the same bunsetsu.
     *
     * @param line the line
     * @return the line without white space
     */
    private static String withoutSpaces(String line) {
        return line.replaceAll("\\s", "");
    }

    /**
     * Writes a text as a JSON string, with the quotes.
     *
     * @param text the text
     * @return the JSON string, in which the quote, the backslash and every character below U+0020 are escaped
     */
    static String jsonEscape(String text) {
        StringBuilder sb = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    /**
     * Processes a batch of segmented lines: calls LLM only for Japanese lines,
     * passes through non-Japanese lines (formulas, ASCII) as-is, validates
     * output, and retries individual failing Japanese lines.
     *
     * <p>It sends one request for the batch, and one or more for each line that is not acceptable.
     *
     * @param inputLines the lines of one batch
     * @return one result for each input line, in order: {@code reading TAB text}, or {@code TAB text} (an empty
     *     reading) for a line that is not Japanese or that the model did not read acceptably
     * @throws Exception if a request fails
     */
    private List<String> processBatch(List<String> inputLines) throws Exception {
        // Separate Japanese lines from pass-through lines
        List<Integer> japaneseIndices = new ArrayList<>();
        List<String> japaneseLines = new ArrayList<>();
        String[] results = new String[inputLines.size()];

        for (int i = 0; i < inputLines.size(); i++) {
            String line = inputLines.get(i);
            if (containsJapanese(line)) {
                japaneseIndices.add(i);
                japaneseLines.add(line);
            } else {
                // Non-Japanese: a kanji-only pair (empty reading), which PairWriter does not write because the line has no tab
                // left after strip()
                results[i] = "\t" + line;
            }
        }

        if (!japaneseLines.isEmpty()) {
            String batchInput = String.join("\n", japaneseLines);
            String response = callVllm(HIRAGANA_PROMPT.formatted(batchInput));

            List<String> responseLines = response.lines()
                    .map(String::strip)
                    .filter(l -> !l.isBlank())
                    .toList();

            // Align response lines to Japanese input lines by index. When the model left a line out, the lines
            // after it are not where they belong, so every line is asked again one by one.
            boolean aligned = responseLines.size() >= japaneseLines.size();
            for (int j = 0; j < japaneseLines.size(); j++) {
                String inputLine = japaneseLines.get(j);
                String responseLine = strict ? firstAcceptable(inputLine, responseLines, japaneseLines.size() == 1)
                        : aligned ? responseLines.get(j) : "";
                int origIndex = japaneseIndices.get(j);

                if (isAcceptable(inputLine, responseLine)) {
                    results[origIndex] = responseLine.isEmpty() ? "\t" + inputLine : responseLine;
                } else {
                    results[origIndex] = retryLine(inputLine);
                }
            }
        }

        List<String> out = new ArrayList<>(java.util.Arrays.asList(results));
        logger.info("Batch of " + inputLines.size() + " lines processed ("
                + japaneseLines.size() + " Japanese, "
                + (inputLines.size() - japaneseLines.size()) + " pass-through)");
        return out;
    }

    /**
     * Finds the answer to a line by its text, in the strict mode.
     *
     * <p>In the strict mode an acceptable answer writes the line back, so the answer to a line can be found wherever
     * it is. LLM-jp 172B writes the format of the answer before it, or only writes the lines back. Asked about one
     * line alone, it often writes only the reading; when the request had that line alone, the first answer line
     * without a tab is taken as its reading, and the pair is checked as usual.
     *
     * @param inputLine the line asked
     * @param responseLines the lines of the answer
     * @param alone true if the request had this line alone
     * @return the first line acceptable for the line, or an empty string if there is none
     */
    private String firstAcceptable(String inputLine, List<String> responseLines, boolean alone) {
        return responseLines.stream()
                .map(l -> alone && !l.contains("\t") ? l + "\t" + inputLine : l)
                .filter(l -> isAcceptable(inputLine, l)).findFirst().orElse("");
    }

    /**
     * Retries a single input line up to {@link #MAX_LINE_RETRIES} times.
     *
     * @param inputLine the line to ask for
     * @return the first acceptable answer; if none is acceptable, the line itself as a pair with an empty reading
     *     ({@code TAB line})
     * @throws Exception if a request fails
     */
    private String retryLine(String inputLine) throws Exception {
        for (int attempt = 1; attempt <= MAX_LINE_RETRIES; attempt++) {
            logger.info("Retrying line (attempt " + attempt + "): " + inputLine);
            String response = callVllm(HIRAGANA_PROMPT.formatted(inputLine));
            List<String> lines = response.lines().map(String::strip).filter(l -> !l.isBlank()).toList();
            String line = strict ? firstAcceptable(inputLine, lines, true) : lines.isEmpty() ? "" : lines.get(0);
            if (isAcceptable(inputLine, line)) {
                return line;
            }
        }
        // Give up: return the input as a kanji-only pair (empty hiragana); PairWriter does not write it because the
        // line has no tab left after strip(), so the line is dropped
        logger.warning("Giving up on line after " + MAX_LINE_RETRIES + " retries: " + inputLine);
        return "\t" + inputLine;
    }

    /**
     * Step 1: Send OCR text to LLM for bunsetsu segmentation.
     * Returns the segmented kanji text (one sentence per line, bunsetsu separated by |).
     *
     * <p>It sends one request for the page, and one more for each line that was split into words.
     *
     * @param ocrText the text of one page; null is the same as empty
     * @return success with the segmented text; failure if the text is blank or a request failed (the reason is in
     *     the result text)
     */
    public ActionResult segment(String ocrText) {
        String text = ocrText == null ? "" : ocrText;
        if (text.isBlank()) {
            return new ActionResult(false, "OCR text is required");
        }
        String prompt = SEGMENT_PROMPT.formatted(text);
        try {
            String response = fixLoneParticles(callVllm(prompt));
            logger.info("Step1 segmentation: " + response.lines().count() + " lines");
            return new ActionResult(true, response);
        } catch (Exception e) {
            logger.log(Level.WARNING, "vLLM call failed (segment)", e);
            return new ActionResult(false, "vLLM error: " + e.getMessage());
        }
    }

    /**
     * Step 2: Convert bunsetsu-segmented kanji text to hiragana/kanji pairs.
     *
     * <p>Processes input in batches of {@code batchSize} lines ({@value #BATCH_SIZE} with the first constructor). For each batch,
     * validates that lines containing Japanese have hiragana readings. Lines that fail
     * validation are retried individually (up to {@value #MAX_LINE_RETRIES} times).
     * Purely ASCII/numeric lines require no hiragana and are passed through.</p>
     *
     * @param segmentedText the lines of step 1; null is the same as empty
     * @return success with the tab-separated hiragana-kanji pairs, one per line; failure if the text is blank or a
     *     request failed (the reason is in the result text)
     */
    public ActionResult toHiragana(String segmentedText) {
        String text = segmentedText == null ? "" : segmentedText;
        if (text.isBlank()) {
            return new ActionResult(false, "Segmented text is required");
        }
        List<String> inputLines = text.lines()
                .map(String::strip)
                .filter(s -> !s.isBlank())
                .toList();

        List<String> results = new ArrayList<>();
        try {
            for (int i = 0; i < inputLines.size(); i += batchSize) {
                List<String> batch = inputLines.subList(i, Math.min(i + batchSize, inputLines.size()));
                List<String> batchResults = processBatch(batch);
                results.addAll(batchResults);
            }
        } catch (Exception e) {
            logger.log(Level.WARNING, "vLLM call failed (toHiragana)", e);
            return new ActionResult(false, "vLLM error: " + e.getMessage());
        }

        String combined = String.join("\n", results);
        logger.info("Step2 hiragana: " + results.size() + " lines total");
        return new ActionResult(true, combined);
    }

}
