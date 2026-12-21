package dev.guardedsearch;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/** Deterministic stand-in: the same text always gives the same vector, different texts give unrelated ones. */
final class FakeEmbeddings implements EmbeddingModel {

    static final int DIMENSIONS = 8;

    static float[] vector(String text) {
        SplittableRandom random = new SplittableRandom(text.hashCode() * 31L + text.length());
        float[] vector = new float[DIMENSIONS];
        for (int i = 0; i < DIMENSIONS; i++) {
            vector[i] = (float) (random.nextDouble() * 2 - 1);
        }
        return vector;
    }

    /** Cosine distance, as pgvector's {@code <=>} defines it. */
    static double distance(String a, String b) {
        float[] x = vector(a);
        float[] y = vector(b);
        double dot = 0, xx = 0, yy = 0;
        for (int i = 0; i < DIMENSIONS; i++) {
            dot += (double) x[i] * y[i];
            xx += (double) x[i] * x[i];
            yy += (double) y[i] * y[i];
        }
        return 1 - dot / Math.sqrt(xx * yy);
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> embeddings = new ArrayList<>();
        for (String text : request.getInstructions()) {
            embeddings.add(new Embedding(vector(text), embeddings.size()));
        }
        return new EmbeddingResponse(embeddings);
    }

    @Override
    public float[] embed(Document document) {
        return vector(document.getText());
    }

    @Override
    public int dimensions() {
        return DIMENSIONS;
    }
}
