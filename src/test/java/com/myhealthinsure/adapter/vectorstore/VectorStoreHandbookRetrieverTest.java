package com.myhealthinsure.adapter.vectorstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhealthinsure.domain.error.HandbookUnavailableException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chroma.vectorstore.ChromaApi;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

class VectorStoreHandbookRetrieverTest {

    @Test
    void missingIndexReturnsNoPassages() {
        assertThat(new VectorStoreHandbookRetriever(Optional::empty, 2).retrieve("PPO-Gold", "knee MRI")).isEmpty();
    }

    @Test
    void returnsTheTopKPassagesText() {
        VectorStore store = mock(VectorStore.class);
        when(store.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(new Document("MRI: 20% coinsurance"), new Document("Copay $250")));

        List<String> passages = new VectorStoreHandbookRetriever(() -> Optional.of(store), 2).retrieve("PPO-Gold", "knee MRI");

        assertThat(passages).containsExactly("MRI: 20% coinsurance", "Copay $250");
        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(store).similaritySearch(request.capture());
        assertThat(request.getValue().getQuery()).isEqualTo("knee MRI");
        assertThat(request.getValue().getTopK()).isEqualTo(2);
    }

    @Test
    void searchesOnlyTheMembersPlanIgnoringCase() {
        VectorStore store = mock(VectorStore.class);
        when(store.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        new VectorStoreHandbookRetriever(() -> Optional.of(store), 2).retrieve("PPO-GOLD", "knee MRI");

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(store).similaritySearch(request.capture());
        assertThat(request.getValue().getFilterExpression())
                .isEqualTo(new FilterExpressionBuilder().eq("plan_key", "ppo-gold").build());
    }

    @Test
    void unreadableIndexRaisesHandbookUnavailable() {
        VectorStore store = mock(VectorStore.class);
        when(store.similaritySearch(any(SearchRequest.class)))
                .thenThrow(new IllegalStateException("index corrupt"));

        assertThatThrownBy(() -> new VectorStoreHandbookRetriever(() -> Optional.of(store), 2).retrieve("PPO-Gold", "q"))
                .isInstanceOf(HandbookUnavailableException.class)
                .hasMessage("IllegalStateException: index corrupt");
    }

    @Test
    void unreachableChromaRaisesHandbookUnavailable() {
        assertThatThrownBy(() -> new VectorStoreHandbookRetriever(() -> {
                    throw new org.springframework.web.client.ResourceAccessException("Connection refused");
                }, 2).retrieve("PPO-Gold", "q"))
                .isInstanceOf(HandbookUnavailableException.class)
                .hasMessageContaining("Connection refused");
    }

    @Test
    void chromaIndexWithoutTheCollectionIsEmptyAndCreatesNothing() {
        ChromaApi api = mock(ChromaApi.class);
        when(api.getCollection("t", "d", "langchain")).thenReturn(null);

        var index = new ChromaHandbookIndex(api, mock(EmbeddingModel.class), "t", "d", "langchain");

        assertThat(index.get()).isEmpty();
        verify(api, never()).createCollection(eq("t"), eq("d"), any());
    }
}
