package dev.guardedsearch;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/** Like real embeddings, texts fall into clusters, so some passages are close to many others. */
final class ClusteredEmbeddings implements EmbeddingModel {

    private final int dimensions;
    private final int clusters;

    ClusteredEmbeddings(int dimensions, int clusters) {
        this.dimensions = dimensions;
        this.clusters = clusters;
    }

    float[] vector(String text) {
        long hash = text.hashCode() * 1_000_003L + text.length();
        SplittableRandom own = new SplittableRandom(hash);
        SplittableRandom cluster = new SplittableRandom(Math.floorMod(hash, (long) clusters) * 7919 + 13);
        float[] vector = new float[dimensions];
        for (int i = 0; i < dimensions; i++) {
            vector[i] = (float) (cluster.nextGaussian() + 0.9 * own.nextGaussian());
        }
        return vector;
    }

    double distance(String a, String b) {
        float[] x = vector(a);
        float[] y = vector(b);
        double dot = 0, xx = 0, yy = 0;
        for (int i = 0; i < dimensions; i++) {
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
        return dimensions;
    }
}
