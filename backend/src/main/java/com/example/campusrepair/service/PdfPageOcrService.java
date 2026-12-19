package com.example.campusrepair.service;

import org.apache.pdfbox.pdmodel.PDDocument;

/** OCR fallback for a single PDF page that has no extractable text. */
public interface PdfPageOcrService {

    default boolean isAvailable() {
        return true;
    }

    String recognize(PDDocument document, int zeroBasedPageIndex);
}
