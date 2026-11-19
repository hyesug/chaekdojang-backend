package com.chaekdojang.api.domain.assistant;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

/**
 * AI 독서 도우미(RAG) 설정. 키와 응답 API 주소는 ai-summary(OpenAI)를 함께 쓴다.
 * enabled 가 false 면 이 기능의 클라이언트는 외부로 요청을 보내지 않고, 색인 스케줄러도 돌지 않는다.
 */
@Component
@ConfigurationProperties(prefix = "app.reading-assistant")
public class ReadingAssistantProperties {
    private boolean enabled = false;
    /** 공개 독후감 전체 검색 스위치. enabled 와 함께 켜져 있어야 동작한다. */
    private boolean globalEnabled = false;
    private String chatModel = "gpt-5.5";
    private String embeddingModel = "text-embedding-3-small";
    private int embeddingDimensions = 1536;
    private String embeddingsUrl = "https://api.openai.com/v1/embeddings";
    private int embeddingBatchSize = 32;
    private DataSize maxResponseSize = DataSize.ofMegabytes(4);
    private Duration timeout = Duration.ofSeconds(20);
    private int chunkMaxChars = 1500;

    // 색인
    private boolean schedulerEnabled = true;
    private int indexBatchSize = 20;
    private int maxIndexFailures = 3;
    private Duration indexRetryDelay = Duration.ofMinutes(10);

    // 검색·답변
    private int retrievalTopK = 6;
    /** 전체 검색: 가까운 청크를 이만큼 뽑은 뒤, 글·작성자가 겹치지 않게 골라 globalTopK 개를 쓴다. */
    private int globalCandidatePool = 40;
    private int globalTopK = 8;
    private int globalMaxReviewsPerAuthor = 2;
    private double minSimilarity = 0.2;
    private int maxQuestionChars = 500;
    private int maxOutputTokens = 1600;
    private int dailyQuestionLimit = 20;

    // 비용 기록용 단가(USD / 100만 토큰). 0 이면 비용을 0 으로 기록한다.
    private double chatInputCostPerMillionTokens = 0;
    private double chatOutputCostPerMillionTokens = 0;
    private double embeddingCostPerMillionTokens = 0;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isGlobalEnabled() { return globalEnabled; }
    public void setGlobalEnabled(boolean globalEnabled) { this.globalEnabled = globalEnabled; }
    public int getGlobalCandidatePool() { return globalCandidatePool; }
    public void setGlobalCandidatePool(int globalCandidatePool) { this.globalCandidatePool = globalCandidatePool; }
    public int getGlobalTopK() { return globalTopK; }
    public void setGlobalTopK(int globalTopK) { this.globalTopK = globalTopK; }
    public int getGlobalMaxReviewsPerAuthor() { return globalMaxReviewsPerAuthor; }
    public void setGlobalMaxReviewsPerAuthor(int globalMaxReviewsPerAuthor) { this.globalMaxReviewsPerAuthor = globalMaxReviewsPerAuthor; }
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
    public boolean isSchedulerEnabled() { return schedulerEnabled; }
    public void setSchedulerEnabled(boolean schedulerEnabled) { this.schedulerEnabled = schedulerEnabled; }
    public int getIndexBatchSize() { return indexBatchSize; }
    public void setIndexBatchSize(int indexBatchSize) { this.indexBatchSize = indexBatchSize; }
    public int getMaxIndexFailures() { return maxIndexFailures; }
    public void setMaxIndexFailures(int maxIndexFailures) { this.maxIndexFailures = maxIndexFailures; }
    public Duration getIndexRetryDelay() { return indexRetryDelay; }
    public void setIndexRetryDelay(Duration indexRetryDelay) { this.indexRetryDelay = indexRetryDelay; }
    public int getRetrievalTopK() { return retrievalTopK; }
    public void setRetrievalTopK(int retrievalTopK) { this.retrievalTopK = retrievalTopK; }
    public double getMinSimilarity() { return minSimilarity; }
    public void setMinSimilarity(double minSimilarity) { this.minSimilarity = minSimilarity; }
    public int getMaxQuestionChars() { return maxQuestionChars; }
    public void setMaxQuestionChars(int maxQuestionChars) { this.maxQuestionChars = maxQuestionChars; }
    public int getMaxOutputTokens() { return maxOutputTokens; }
    public void setMaxOutputTokens(int maxOutputTokens) { this.maxOutputTokens = maxOutputTokens; }
    public int getDailyQuestionLimit() { return dailyQuestionLimit; }
    public void setDailyQuestionLimit(int dailyQuestionLimit) { this.dailyQuestionLimit = dailyQuestionLimit; }
    public double getChatInputCostPerMillionTokens() { return chatInputCostPerMillionTokens; }
    public void setChatInputCostPerMillionTokens(double value) { this.chatInputCostPerMillionTokens = value; }
    public double getChatOutputCostPerMillionTokens() { return chatOutputCostPerMillionTokens; }
    public void setChatOutputCostPerMillionTokens(double value) { this.chatOutputCostPerMillionTokens = value; }
    public double getEmbeddingCostPerMillionTokens() { return embeddingCostPerMillionTokens; }
    public void setEmbeddingCostPerMillionTokens(double value) { this.embeddingCostPerMillionTokens = value; }
}
