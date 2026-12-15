package com.getjobs.application.service;

import com.getjobs.application.entity.AiEntity;
import com.getjobs.application.mapper.AiMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * AI 服务（Spring 管理）
 * 从数据库配置获取 BASE_URL、API_KEY、MODEL 并发起 AI 请求。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class AiService {
    private static final String OPENCODE_CLIENT_NAME = "get-jobs";
    private static final String USER_AGENT = "get-jobs/2.0.1";
    private static final String ANTHROPIC_VERSION = "2023-06-01";
    private static final int DEFAULT_MAX_TOKENS = 1024;
    private static final String DEFAULT_TEST_PROMPT = "请回复OK";

    private final ConfigService configService;
    private final AiMapper aiMapper;
    // OpenCode Go 要求携带稳定的 x-opencode-session 头用于路由与缓存亲和，否则可能返回 400 MissingSessionID
    private final String opencodeSessionId = "ses_" + UUID.randomUUID().toString().replace("-", "");

    /**
     * 发送 AI 请求（非流式）并返回回复内容。
     * @param content 用户消息内容
     * @return AI 回复文本
     */
    public String sendRequest(String content) {
        // 读取并校验配置
        var cfg = configService.getAiConfigs();
        return sendRequest(content, cfg.get("BASE_URL"), cfg.get("API_KEY"), cfg.get("MODEL"));
    }

    /**
     * 使用指定配置发送 AI 请求（非流式）并返回回复内容。
     *
     * @param content 用户消息内容
     * @param baseUrl API Base URL
     * @param apiKey  API Key
     * @param model   模型名称
     * @return AI 回复文本
     */
    public String sendRequest(String content, String baseUrl, String apiKey, String model) {
        validateAiConfig(baseUrl, apiKey, model);
        String trimmedBaseUrl = baseUrl.trim();
        String trimmedApiKey = apiKey.trim();
        String trimmedModel = model.trim();

        // 根据服务商与模型类型选择兼容的端点（Chat Completions / Responses / Anthropic Messages）
        String endpoint = resolveEndpoint(trimmedBaseUrl, trimmedModel);

        int timeoutInSeconds = 60;

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutInSeconds))
                .build();

        // 构建 JSON 请求体
        JSONObject requestData = buildRequestBody(endpoint, trimmedModel, content);
        HttpRequest request = buildHttpRequest(endpoint, trimmedApiKey, requestData.toString());

        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JSONObject responseObject = new JSONObject(response.body());

                String requestId = responseObject.optString("id");
                long created = responseObject.optLong("created", 0);
                String usedModel = responseObject.optString("model");

                String responseContent = extractResponseContent(endpoint, response.body(), responseObject);

                JSONObject usageObject = responseObject.optJSONObject("usage");
                int promptTokens = usageObject != null
                        ? usageObject.optInt("prompt_tokens", usageObject.optInt("input_tokens", -1))
                        : -1;
                int completionTokens = usageObject != null
                        ? usageObject.optInt("completion_tokens", usageObject.optInt("output_tokens", -1))
                        : -1;
                int totalTokens = usageObject != null ? usageObject.optInt("total_tokens", -1) : -1;

                LocalDateTime createdTime = created > 0
                        ? Instant.ofEpochSecond(created).atZone(ZoneId.systemDefault()).toLocalDateTime()
                        : LocalDateTime.now();
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

                log.info("AI响应: id={}, time={}, model={}, promptTokens={}, completionTokens={}, totalTokens={}",
                        requestId, createdTime.format(formatter), usedModel, promptTokens, completionTokens, totalTokens);

                return responseContent;
            } else {
                // 更详细的错误日志，便于定位 400 问题
                log.error("AI请求失败: status={}, endpoint={}, body={}", response.statusCode(), endpoint, response.body());
                // 针对 Responses-only 模型误用 Chat Completions 的常见错误做一次自动重试
                if (!endpoint.endsWith("/responses") && !endpoint.endsWith("/messages") && containsReasoningParamError(response.body())) {
                    String fallbackEndpoint = buildResponsesEndpoint(trimmedBaseUrl);
                    log.warn("检测到 reasoning 相关参数错误，自动切换到 Responses API 重试: {}", fallbackEndpoint);
                    return sendRequestViaResponses(content, trimmedApiKey, trimmedModel, fallbackEndpoint);
                }
                throw new RuntimeException("AI请求失败，状态码: " + response.statusCode() + ", 详情: " + response.body());
            }
        } catch (Exception e) {
            log.error("调用AI服务异常", e);
            throw e instanceof RuntimeException ? (RuntimeException) e : new RuntimeException(e);
        }
    }

    /**
     * 测试 AI 模型连接。未传入的字段会自动回退读取数据库已保存的配置。
     *
     * @param baseUrl 可选覆盖的 BASE_URL
     * @param apiKey  可选覆盖的 API_KEY
     * @param model   可选覆盖的 MODEL
     * @param prompt  可选测试提示词，默认使用简短问候
     * @return 包含回复文本、模型、端点和耗时的结果 Map
     */
    public Map<String, Object> testConnection(String baseUrl, String apiKey, String model, String prompt) {
        String resolvedBaseUrl = isBlank(baseUrl) ? configService.getConfigValue("BASE_URL") : baseUrl.trim();
        String resolvedApiKey = isBlank(apiKey) ? configService.getConfigValue("API_KEY") : apiKey.trim();
        String resolvedModel = isBlank(model) ? configService.getConfigValue("MODEL") : model.trim();
        validateAiConfig(resolvedBaseUrl, resolvedApiKey, resolvedModel);

        String testPrompt = isBlank(prompt) ? DEFAULT_TEST_PROMPT : prompt.trim();
        String endpoint = resolveEndpoint(resolvedBaseUrl, resolvedModel);

        long startTime = System.currentTimeMillis();
        String reply = sendRequest(testPrompt, resolvedBaseUrl, resolvedApiKey, resolvedModel);
        long latencyMs = System.currentTimeMillis() - startTime;

        Map<String, Object> result = new HashMap<>();
        result.put("reply", reply);
        result.put("model", resolvedModel);
        result.put("endpoint", endpoint);
        result.put("latencyMs", latencyMs);
        return result;
    }

    private void validateAiConfig(String baseUrl, String apiKey, String model) {
        if (isBlank(baseUrl)) {
            throw new IllegalArgumentException("缺少必要配置: BASE_URL，请先在环境配置页面填写");
        }
        String trimmedUrl = baseUrl.trim().toLowerCase();
        if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
            throw new IllegalArgumentException("BASE_URL 格式无效，必须以 http:// 或 https:// 开头");
        }
        if (isBlank(apiKey)) {
            throw new IllegalArgumentException("缺少必要配置: API_KEY，请先在环境配置页面填写");
        }
        if (isBlank(model)) {
            throw new IllegalArgumentException("缺少必要配置: MODEL，请先在环境配置页面填写");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    String getOpencodeSessionId() {
        return opencodeSessionId;
    }

    boolean isOpencodeEndpoint(String baseUrl) {
        if (baseUrl == null) return false;
        String lower = baseUrl.toLowerCase();
        return lower.contains("opencode.ai") || lower.contains("/zen/go");
    }

    String resolveEndpoint(String baseUrl, String model) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/chat/completions")
                || normalized.endsWith("/responses")
                || normalized.endsWith("/messages")) {
            return normalized;
        }
        if (isAnthropicMessagesModel(normalized, model)) {
            return buildMessagesEndpoint(normalized);
        }
        if (!isOpencodeEndpoint(normalized) && isResponsesModel(model)) {
            return buildResponsesEndpoint(normalized);
        }
        return buildChatCompletionsEndpoint(normalized);
    }

    private boolean isAnthropicMessagesModel(String baseUrl, String model) {
        String lowerUrl = baseUrl == null ? "" : baseUrl.toLowerCase();
        if (lowerUrl.contains("api.anthropic.com")) {
            return true;
        }
        if (!isOpencodeEndpoint(baseUrl) || model == null) {
            return false;
        }
        String lowerModel = model.toLowerCase();
        return lowerModel.contains("minimax") || lowerModel.contains("claude");
    }

    private JSONObject buildRequestBody(String endpoint, String model, String content) {
        JSONObject requestData = new JSONObject();
        requestData.put("model", model);
        requestData.put("temperature", 0.5);
        if (endpoint.endsWith("/responses")) {
            // Responses API 采用 input 字段
            requestData.put("input", content);
        } else if (endpoint.endsWith("/messages")) {
            // Anthropic Messages API（例如 OpenCode Go 上的 MiniMax / Claude 模型）
            requestData.put("max_tokens", DEFAULT_MAX_TOKENS);
            JSONArray messages = new JSONArray();
            JSONObject message = new JSONObject();
            message.put("role", "user");
            message.put("content", content);
            messages.put(message);
            requestData.put("messages", messages);
        } else {
            // Chat Completions API 使用 messages
            JSONArray messages = new JSONArray();
            JSONObject message = new JSONObject();
            message.put("role", "user");
            message.put("content", content);
            messages.put(message);
            requestData.put("messages", messages);
        }
        return requestData;
    }

    HttpRequest buildHttpRequest(String endpoint, String apiKey, String requestBody) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                // 某些服务（例如 Azure OpenAI）需要 api-key 头，额外加一层兼容
                .header("api-key", apiKey)
                // 兼容 OpenCode Go 请求头规范：稳定会话 ID、请求追踪 ID 与客户端标识
                .header("User-Agent", USER_AGENT)
                .header("x-opencode-session", opencodeSessionId)
                .header("x-opencode-request", UUID.randomUUID().toString())
                .header("x-opencode-client", OPENCODE_CLIENT_NAME);

        if (endpoint.endsWith("/messages")) {
            builder.header("x-api-key", apiKey)
                    .header("anthropic-version", ANTHROPIC_VERSION);
        }

        return builder.POST(HttpRequest.BodyPublishers.ofString(requestBody)).build();
    }

    private String extractResponseContent(String endpoint, String rawBody, JSONObject responseObject) {
        if (endpoint.endsWith("/messages")) {
            JSONArray contentArray = responseObject.optJSONArray("content");
            if (contentArray != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < contentArray.length(); i++) {
                    JSONObject block = contentArray.optJSONObject(i);
                    if (block == null) continue;
                    String type = block.optString("type", "");
                    if ("text".equals(type) || type.isEmpty()) {
                        String text = block.optString("text", "");
                        if (!text.isEmpty()) {
                            sb.append(text);
                        }
                    }
                }
                if (sb.length() > 0) {
                    return sb.toString();
                }
            }
            return extractChoicesContentOrRaw(responseObject, rawBody);
        }

        if (endpoint.endsWith("/responses")) {
            // Responses API：优先读取 output_text
            String responseContent = responseObject.optString("output_text", null);
            if (responseContent != null && !responseContent.isEmpty()) {
                return responseContent;
            }
            return extractChoicesContentOrRaw(responseObject, rawBody);
        }

        // Chat Completions API
        return extractChoicesContentOrRaw(responseObject, rawBody);
    }

    private String extractChoicesContentOrRaw(JSONObject responseObject, String rawBody) {
        try {
            JSONObject messageObject = responseObject.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message");
            String content = messageObject.optString("content", "");
            if (!content.isEmpty()) {
                return content;
            }
            String reasoningContent = messageObject.optString("reasoning_content", "");
            if (!reasoningContent.isEmpty()) {
                return reasoningContent;
            }
        } catch (Exception ignore) {
        }
        return rawBody;
    }

    private String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null) return "";
        String trimmed = baseUrl.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    /**
     * 根据配置构造 chat/completions 端点，避免重复拼接 /v1
     */
    private String buildChatCompletionsEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/chat/completions")) {
            return normalized;
        }
        // 如果 baseUrl 已经包含 /v1（常见配置为 https://api.openai.com/v1 或 https://opencode.ai/zen/go/v1），则只拼接 /chat/completions
        if (normalized.endsWith("/v1") || normalized.contains("/v1/")) {
            return normalized + "/chat/completions";
        }
        return normalized + "/v1/chat/completions";
    }

    /**
     * 构造 Responses API 端点
     */
    private String buildResponsesEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/responses")) {
            return normalized;
        }
        if (normalized.endsWith("/v1") || normalized.contains("/v1/")) {
            return normalized + "/responses";
        }
        return normalized + "/v1/responses";
    }

    /**
     * 构造 Anthropic Messages API 端点（用于 OpenCode Go 上的 MiniMax / Claude 等模型）
     */
    private String buildMessagesEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/messages")) {
            return normalized;
        }
        if (normalized.endsWith("/v1") || normalized.contains("/v1/")) {
            return normalized + "/messages";
        }
        return normalized + "/v1/messages";
    }

    /**
     * 粗略识别需要使用 Responses API 的模型（o-系列、4.1、reasoner 等）
     */
    private boolean isResponsesModel(String model) {
        if (model == null) return false;
        String m = model.toLowerCase();
        return m.contains("o1") || m.contains("o3") || m.contains("o4")
                || m.contains("4.1") || m.contains("reasoner")
                || m.contains("4o-mini") || m.contains("gpt-4o-mini");
    }

    /**
     * 检查错误响应中是否包含 reasoning 相关参数错误（如 reasoning.summary unsupported_value）
     */
    private boolean containsReasoningParamError(String body) {
        if (body == null) return false;
        String s = body.toLowerCase();
        return (s.contains("reasoning") && s.contains("unsupported_value"))
                || s.contains("reasoning.summary");
    }

    /**
     * 使用 Responses API 发送一次请求（用于自动降级/重试）
     */
    private String sendRequestViaResponses(String content, String apiKey, String model, String endpoint) {
        int timeoutInSeconds = 60;
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutInSeconds))
                .build();

        JSONObject requestData = buildRequestBody(endpoint, model, content);
        HttpRequest request = buildHttpRequest(endpoint, apiKey, requestData.toString());

        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JSONObject resp = new JSONObject(response.body());
                return extractResponseContent(endpoint, response.body(), resp);
            }
            log.error("Responses API 调用失败: status={}, endpoint={}, body={}", response.statusCode(), endpoint, response.body());
            throw new RuntimeException("AI请求失败，状态码: " + response.statusCode() + ", 详情: " + response.body());
        } catch (Exception e) {
            log.error("Responses API 调用异常", e);
            throw e instanceof RuntimeException ? (RuntimeException) e : new RuntimeException(e);
        }
    }

    // ================= 合并的 AI 配置管理方法 =================

    /**
     * 获取AI配置（获取最新一条，如果不存在则创建默认配置）
     */
    @Transactional(readOnly = true)
    public AiEntity getAiConfig() {
        var list = aiMapper.selectList(null);
        AiEntity aiEntity = (list == null || list.isEmpty()) ? null : list.get(list.size() - 1);
        if (aiEntity == null) {
            aiEntity = createDefaultConfig();
        }
        return aiEntity;
    }

    /**
     * 获取所有AI配置
     */
    @Transactional(readOnly = true)
    public java.util.List<AiEntity> getAllAiConfigs() {
        return aiMapper.selectList(null);
    }

    /**
     * 根据ID获取AI配置
     */
    @Transactional(readOnly = true)
    public AiEntity getAiConfigById(Long id) {
        return aiMapper.selectById(id);
    }

    /**
     * 保存或更新AI配置（introduce/prompt）
     */
    @Transactional
    public AiEntity saveOrUpdateAiConfig(String introduce, String prompt) {
        var list = aiMapper.selectList(null);
        AiEntity aiEntity = (list == null || list.isEmpty()) ? null : list.get(list.size() - 1);

        if (aiEntity == null) {
            aiEntity = new AiEntity();
            aiEntity.setIntroduce(introduce);
            aiEntity.setPrompt(prompt);
            aiEntity.setCreatedAt(java.time.LocalDateTime.now());
            aiEntity.setUpdatedAt(java.time.LocalDateTime.now());
            aiMapper.insert(aiEntity);
            log.info("创建新的AI配置，ID: {}", aiEntity.getId());
        } else {
            aiEntity.setIntroduce(introduce);
            aiEntity.setPrompt(prompt);
            aiEntity.setUpdatedAt(java.time.LocalDateTime.now());
            aiMapper.updateById(aiEntity);
            log.info("更新AI配置，ID: {}", aiEntity.getId());
        }

        return aiEntity;
    }

    /**
     * 删除AI配置
     */
    @Transactional
    public boolean deleteAiConfig(Long id) {
        int result = aiMapper.deleteById(id);
        if (result > 0) {
            log.info("删除AI配置成功，ID: {}", id);
            return true;
        }
        return false;
    }

    /**
     * 创建默认配置
     */
    @Transactional
    protected AiEntity createDefaultConfig() {
        AiEntity aiEntity = new AiEntity();
        aiEntity.setIntroduce("请在此填写您的技能介绍");
        aiEntity.setPrompt("请在此填写AI提示词模板");
        aiEntity.setCreatedAt(java.time.LocalDateTime.now());
        aiEntity.setUpdatedAt(java.time.LocalDateTime.now());
        aiMapper.insert(aiEntity);
        log.info("创建默认AI配置，ID: {}", aiEntity.getId());
        return aiEntity;
    }
}