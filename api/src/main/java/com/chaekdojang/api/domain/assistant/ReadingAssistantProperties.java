package com.chaekdojang.api.domain.assistant;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

/**
 * AI 독서 도우미(RAG) 설정. 키와 응답 API 주소는 ai-summary(OpenAI)를 함께 쓴다.
 * enabled 가 false 면 이 기능의 클라이언트는 외부로 요청을 보내지 않는다.
 */
@Component
@ConfigurationProperties(prefix = "app.reading-assistant")
public class ReadingAssistantProperties {
    private boolean enabled = false;
    private String chatModel = "gpt-5.5";
    private String embeddingModel = "text-embedding-3-small";
    private int embeddingDimensions = 1536;
    private String embeddingsUrl = "https://api.openai.com/v1/embeddings";
    private int embeddingBatchSize = 32;
    private DataSize maxResponseSize = DataSize.ofMegabytes(4);
    private Duration timeout = Duration.ofSeconds(20);
    private int chunkMaxChars = 1500;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getChatModel() { return chatModel; }
    public void setChatModel(String chatModel) { this.chatModel = chatModel; }
    public String getEmbeddingModel() { return embeddingModel; }
    public void setEmbeddingModel(String embeddingModel) { this.embeddingModel = embeddingModel; }
    public int getEmbeddingDimensions() { return embeddingDimensions; }
    public void setEmbeddingDimensions(int embeddingDimensions) { this.embeddingDimensions = embeddingDimensions; }
    public String getEmbeddingsUrl() { return embeddingsUrl; }
    public void setEmbeddingsUrl(String embeddingsUrl) { this.embeddingsUrl = embeddingsUrl; }
    public int getEmbeddingBatchSize() { return embeddingBatchSize; }
    public void setEmbeddingBatchSize(int embeddingBatchSize) { this.embeddingBatchSize = embeddingBatchSize; }
    public DataSize getMaxResponseSize() { return maxResponseSize; }
    public void setMaxResponseSize(DataSize maxResponseSize) { this.maxResponseSize = maxResponseSize; }
    public Duration getTimeout() { return timeout; }
    public void setTimeout(Duration timeout) { this.timeout = timeout; }
    public int getChunkMaxChars() { return chunkMaxChars; }
    public void setChunkMaxChars(int chunkMaxChars) { this.chunkMaxChars = chunkMaxChars; }
}
