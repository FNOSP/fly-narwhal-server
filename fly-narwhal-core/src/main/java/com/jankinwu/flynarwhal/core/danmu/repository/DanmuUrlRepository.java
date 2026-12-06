package com.jankinwu.flynarwhal.core.danmu.repository;

import java.util.List;

public interface DanmuUrlRepository {
    List<String> findUrlsByGuid(String guid);

    List<String> findUrlsByParentGuid(String parentGuid);

    void saveUrls(String guid, String parentGuid, List<String> urls);

    /**
     * Drops every stored URL of one episode, so its mapping is resolved again
     * instead of being served from a source that produced no danmaku.
     */
    void deleteUrls(String guid, String parentGuid);
}

