package com.centroid.testautomation.core.ai;

import java.util.List;
import java.util.Optional;

/** A chat model that answers one system + user message with JSON text. Any failure returns empty; it never throws. */
public interface ChatJson {

    Optional<String> chatJson(String system, String user);

    /** As above, attaching base64 PNG pictures to the user message (models that can read pictures only). */
    Optional<String> chatJson(String system, String user, List<String> imagesBase64);

    /** Where the question goes, shown to the user: for example "Ollama (gpt-oss)". */
    String label();
}
