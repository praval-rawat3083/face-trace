package com.faceid.eval;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class LfwParser {

    /**
     * Parses a pairs.txt file according to the standard LFW format.
     * First line: "10 300" (number of folds, number of pairs per split per fold).
     * For each fold:
     * - 300 matched lines: "Name idx1 idx2"
     * - 300 mismatched lines: "Name1 idx1 Name2 idx2"
     *
     * If perFold is specified (e.g. 25), takes the first K matched and first K mismatched lines of each fold.
     *
     * @param pairsFile Path to pairs.txt
     * @param perFold Optional cap K per split per fold (or null / <= 0 for all)
     * @return List of parsed LfwPair objects
     */
    public static List<LfwPair> parse(Path pairsFile, Integer perFold) throws IOException {
        if (!Files.exists(pairsFile)) {
            throw new IllegalArgumentException("pairs.txt does not exist at: " + pairsFile);
        }

        List<LfwPair> result = new ArrayList<>();

        try (BufferedReader reader = Files.newBufferedReader(pairsFile)) {
            String headerLine = reader.readLine();
            while (headerLine != null && headerLine.trim().isEmpty()) {
                headerLine = reader.readLine();
            }

            if (headerLine == null) {
                throw new IllegalArgumentException("pairs.txt is empty");
            }

            String[] headerTokens = headerLine.trim().split("\\s+");
            if (headerTokens.length < 2) {
                throw new IllegalArgumentException("Invalid pairs.txt header: " + headerLine);
            }

            int numFolds = Integer.parseInt(headerTokens[0]);
            int pairsPerSplit = Integer.parseInt(headerTokens[1]);

            int pairCounter = 1;

            for (int fold = 1; fold <= numFolds; fold++) {
                // 1. Read matched lines
                List<LfwPair> matchedInFold = new ArrayList<>();
                for (int m = 0; m < pairsPerSplit; m++) {
                    String line = reader.readLine();
                    if (line == null) {
                        throw new IOException("Unexpected EOF while reading matched pairs in fold " + fold);
                    }
                    line = line.trim();
                    if (line.isEmpty()) {
                        m--;
                        continue;
                    }
                    String[] tokens = line.split("\\s+");
                    if (tokens.length < 3) {
                        throw new IOException("Malformed matched pair line: " + line);
                    }
                    String name = tokens[0];
                    int idx1 = Integer.parseInt(tokens[1]);
                    int idx2 = Integer.parseInt(tokens[2]);

                    String img1 = formatImagePath(name, idx1);
                    String img2 = formatImagePath(name, idx2);

                    matchedInFold.add(new LfwPair(pairCounter++, fold, img1, img2, 1));
                }

                // 2. Read mismatched lines
                List<LfwPair> mismatchedInFold = new ArrayList<>();
                for (int mm = 0; mm < pairsPerSplit; mm++) {
                    String line = reader.readLine();
                    if (line == null) {
                        throw new IOException("Unexpected EOF while reading mismatched pairs in fold " + fold);
                    }
                    line = line.trim();
                    if (line.isEmpty()) {
                        mm--;
                        continue;
                    }
                    String[] tokens = line.split("\\s+");
                    if (tokens.length < 4) {
                        throw new IOException("Malformed mismatched pair line: " + line);
                    }
                    String name1 = tokens[0];
                    int idx1 = Integer.parseInt(tokens[1]);
                    String name2 = tokens[2];
                    int idx2 = Integer.parseInt(tokens[3]);

                    String img1 = formatImagePath(name1, idx1);
                    String img2 = formatImagePath(name2, idx2);

                    mismatchedInFold.add(new LfwPair(pairCounter++, fold, img1, img2, 0));
                }

                // Apply perFold filtering if requested
                int takeMatched = (perFold != null && perFold > 0) ? Math.min(perFold, matchedInFold.size()) : matchedInFold.size();
                int takeMismatched = (perFold != null && perFold > 0) ? Math.min(perFold, mismatchedInFold.size()) : mismatchedInFold.size();

                for (int i = 0; i < takeMatched; i++) {
                    result.add(matchedInFold.get(i));
                }
                for (int i = 0; i < takeMismatched; i++) {
                    result.add(mismatchedInFold.get(i));
                }
            }
        }

        return result;
    }

    public static String formatImagePath(String personName, int index) {
        return String.format("%s/%s_%04d.jpg", personName, personName, index);
    }
}
