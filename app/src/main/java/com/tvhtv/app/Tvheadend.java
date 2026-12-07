package com.tvhtv.app;

import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Tvheadend {
    private static final int PAGE_SIZE = 200;
    private static final int MAX_PAGES = 256;
    private static final int JSON_LIMIT = 8 * 1024 * 1024;
    private static final int PLAYLIST_LIMIT = 64 * 1024;
    private static final Pattern PATH_ID = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_-]{1,256}");
    private static final Pattern AUTH_PART = Pattern.compile(
            "(?:^|,)\\s*(?:([\\w-]+)\\s+)?([\\w-]+)\\s*=\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^,\\s]+))");

    public static final class Config {
        final String address, user, password, profile;

        public Config(String address, String user, String password, String profile) throws IllegalArgumentException {
            this.address = normalizeAddress(address);
            this.user = user == null ? "" : user.trim();
            if (this.user.indexOf('\r') >= 0 || this.user.indexOf('\n') >= 0 || this.user.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("用户名包含无效字符");
            }
            this.password = password == null ? "" : password;
            this.profile = profile == null || profile.trim().isEmpty() ? "pass" : profile.trim();
        }
    }

    public static final class ChannelRoute {
        public final String streamUrl, sourceId, sourceName, rawChannelId;

        public ChannelRoute(String streamUrl, String sourceId, String sourceName, String rawChannelId) {
            this.streamUrl = streamUrl == null ? "" : streamUrl;
            this.sourceId = sourceId == null ? "" : sourceId;
            this.sourceName = sourceName == null ? "" : sourceName;
            this.rawChannelId = rawChannelId == null ? "" : rawChannelId;
        }

        public boolean isExternal() {
            return !streamUrl.isEmpty();
        }
    }

    public static final class Channel {
        public final String id, number, name, streamUrl, tvgId, logoUrl, sourceId, sourceName;
        public final List<String> tags;
        public final List<ChannelRoute> routes;

        Channel(String id, String number, String name, List<String> tags, String logoUrl) {
            this(id, number, name, tags, "", "", logoUrl, "tvh", "Tvheadend", null);
        }

        public Channel(
                String id,
                String number,
                String name,
                List<String> tags,
                String streamUrl,
                String tvgId,
                String logoUrl) {
            this(id, number, name, tags, streamUrl, tvgId, logoUrl, "", "", null);
        }

        public Channel(
                String id,
                String number,
                String name,
                List<String> tags,
                String streamUrl,
                String tvgId,
                String logoUrl,
                String sourceId,
                String sourceName,
                List<ChannelRoute> routes) {
            this.id = id;
            this.number = number;
            this.name = name;
            this.tags = Collections.unmodifiableList(new ArrayList<>(tags));
            this.streamUrl = streamUrl == null ? "" : streamUrl;
            this.tvgId = tvgId == null ? "" : tvgId;
            this.logoUrl = logoUrl == null ? "" : logoUrl;
            this.sourceId = sourceId == null ? "" : sourceId;
            this.sourceName = sourceName == null ? "" : sourceName;
            if (routes != null && !routes.isEmpty()) {
                this.routes = Collections.unmodifiableList(new ArrayList<>(routes));
            } else {
                this.routes = Collections.singletonList(
                        new ChannelRoute(this.streamUrl, this.sourceId, this.sourceName, this.id));
            }
        }

        public boolean isExternal() {
            return !streamUrl.isEmpty();
        }

        public Channel withMetadata(String newNumber, List<String> newTags, List<ChannelRoute> newRoutes) {
            return new Channel(
                    this.id,
                    newNumber,
                    this.name,
                    newTags,
                    this.streamUrl,
                    this.tvgId,
                    this.logoUrl,
                    this.sourceId,
                    this.sourceName,
                    newRoutes);
        }
    }

    public static final class DvrEntry {
        public final String uuid, eventId, channelId, channelName, title, description, statusText;
        public final long start, stop;
        public final boolean recording, finished, scheduled;

        public DvrEntry(
                String uuid,
                String eventId,
                String channelId,
                String channelName,
                String title,
                String description,
                String statusText,
                long start,
                long stop,
                boolean recording,
                boolean finished,
                boolean scheduled) {
            this.uuid = uuid;
            this.eventId = eventId;
            this.channelId = channelId;
            this.channelName = channelName;
            this.title = title;
            this.description = description;
            this.statusText = statusText;
            this.start = start;
            this.stop = stop;
            this.recording = recording;
            this.finished = finished;
            this.scheduled = scheduled;
        }
    }

    public static final class Program {
        public final String id, channelId, title, description;
        public final long start, end;

        Program(String id, String channelId, String title, String description, long start, long end) {
            this.id = id;
            this.channelId = channelId;
            this.title = title;
            this.description = description;
            this.start = start;
            this.end = end;
        }
    }

    public static final class Stream {
        public final String url;
        public final Map<String, String> headers;

        Stream(URI uri) {
            url = uri.toASCIIString();
            headers = Collections.emptyMap();
        }
    }

    private final Config config;
    private final URI base;
    private final String basicAuthorization;

    Tvheadend(Config config) {
        this.config = config;
        base = URI.create(config.address + "/");
        basicAuthorization = config.user.isEmpty() ? null : "Basic " + Base64.encodeToString(
                (config.user + ":" + config.password).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    List<Channel> channels() throws IOException {
        Map<String, Channel> channels = new LinkedHashMap<>();
        Map<String, String> tagNames = new HashMap<>();
        readPages("api/channel/grid", "&sort=number", "total", "读取频道", new RowReader() {
            private boolean tagsLoaded;

            @Override
            public void read(JSONObject row) throws IOException {
                String id = text(row, "uuid");
                if (!row.optBoolean("enabled", true) || !PATH_ID.matcher(id).matches() || channels.containsKey(id)) return;
                Set<String> tags = new LinkedHashSet<>();
                JSONArray ids = row.optJSONArray("tags");
                if (ids != null && ids.length() > 0) {
                    if (!tagsLoaded) {
                        loadTags(tagNames);
                        tagsLoaded = true;
                    }
                    for (int i = 0; i < ids.length(); i++) {
                        String tag = ids.isNull(i) ? "" : ids.optString(i);
                        String name = tagNames.get(tag);
                        if (name != null && !name.isEmpty()) tags.add(name);
                    }
                }
                String name = text(row, "name");
                String logoUrl = resolveIconUrl(text(row, "icon_public_url"), text(row, "icon"));
                channels.put(id, new Channel(id, text(row, "number"),
                        name.isEmpty() ? "未命名频道" : name, new ArrayList<>(tags), logoUrl));
            }
        });
        return new ArrayList<>(channels.values());
    }

    private String resolveIconUrl(String publicIcon, String rawIcon) {
        String candidate = !publicIcon.isEmpty() ? publicIcon : rawIcon;
        if (candidate.isEmpty()) return "";
        String lower = candidate.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return candidate;
        }
        if (lower.contains("://")) {
            // Skip local/unresolvable schemes like file:// or picon:// when no imagecache URL is exposed
            return "";
        }
        try {
            String rel = candidate.startsWith("/") ? candidate.substring(1) : candidate;
            return base.resolve(rel).toASCIIString();
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    public boolean isSameOriginUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            return sameOrigin(base, URI.create(url));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public byte[] fetchIconBytes(String url, int sizeLimit) throws IOException {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IOException("台标地址无效", e);
        }
        if (!sameOrigin(base, uri)) {
            throw new IOException("非同源台标地址");
        }
        return requestBytes(uri, "读取台标", sizeLimit);
    }

    private void loadTags(Map<String, String> names) throws IOException {
        final String operation = "读取频道标签";
        JSONArray rows;
        try {
            rows = entries(readJson(base.resolve("api/channeltag/list"), operation), operation);
        } catch (HttpFailure failure) {
            if (failure.status == 403 || failure.unsupported()) return;
            throw failure;
        }
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String key = text(row, "key");
            if (!key.isEmpty()) names.put(key, text(row, "val"));
        }
    }

    List<Program> guide(List<Channel> channels, long startEpochSecond, long endEpochSecond) throws IOException {
        if (channels.isEmpty() || startEpochSecond >= endEpochSecond) return Collections.emptyList();
        Set<String> channelIds = new HashSet<>();
        for (Channel channel : channels) channelIds.add(channel.id);
        String filter = "[{\"field\":\"start\",\"type\":\"numeric\",\"comparison\":\"lt\",\"value\":"
                + endEpochSecond + "},{\"field\":\"stop\",\"type\":\"numeric\",\"comparison\":\"gt\",\"value\":"
                + startEpochSecond + "}]";
        String query = "&sort=start&dir=ASC&filter=" + encode(filter);
        List<Program> programs = new ArrayList<>();
        Set<String> eventIds = new HashSet<>();
        readPages("api/epg/events/grid", query, "totalCount", "读取节目单", row -> {
            String channelId = text(row, "channelUuid");
            if (!channelIds.contains(channelId)) return;
            long start = row.optLong("start", Long.MIN_VALUE);
            long end = row.optLong("stop", Long.MIN_VALUE);
            if (start == Long.MIN_VALUE || end <= start || start >= endEpochSecond || end <= startEpochSecond) return;
            String id = text(row, "eventId");
            if (id.isEmpty() || !eventIds.add(id)) return;
            String title = text(row, "title");
            String description = text(row, "description");
            if (description.isEmpty()) description = text(row, "summary");
            programs.add(new Program(id, channelId, title.isEmpty() ? "未命名节目" : title, description, start, end));
        });
        return programs;
    }

    Stream stream(Channel channel) throws IOException {
        if (channel.id == null || !PATH_ID.matcher(channel.id).matches()) {
            throw new IOException("频道标识无效，无法播放");
        }
        String path = "stream/channel/" + channel.id;
        String query = "?profile=" + encode(config.profile);
        URI direct = base.resolve(path + query);
        URI playlist = base.resolve("play/ticket/" + path + query + "&playlist=m3u");
        String content;
        try {
            content = request(playlist, "获取播放凭据", PLAYLIST_LIMIT);
        } catch (HttpFailure failure) {
            // The player can follow redirects, so username and password stay in API requests.
            if (basicAuthorization == null && failure.unsupported()) return new Stream(direct);
            throw failure;
        }
        for (String line : content.split("\\r?\\n")) {
            line = line.trim();
            if (line.isEmpty() || line.charAt(0) == '#' || line.charAt(0) == '\ufeff') continue;
            try {
                URI reference = new URI(line);
                URI target = playlist.resolve(reference);
                if (line.startsWith("stream/")) target = base.resolve(reference);
                if (!sameOrigin(direct, target) || target.getRawUserInfo() != null || target.getRawFragment() != null
                        || !direct.getPath().equals(target.getPath())) continue;
                String rawQuery = target.getRawQuery();
                if (rawQuery == null) continue;
                for (String parameter : rawQuery.split("&")) {
                    if (!parameter.startsWith("ticket=")) continue;
                    String ticket = URLDecoder.decode(parameter.substring(7), "UTF-8");
                    if (TICKET.matcher(ticket).matches()) {
                        return new Stream(URI.create(direct.toASCIIString() + "&ticket=" + ticket));
                    }
                }
            } catch (URISyntaxException | IllegalArgumentException invalidUrl) {
                // Continue looking for a usable media URL in the playlist.
            }
        }
        throw new IOException("服务器未返回此频道的有效播放凭据，请检查服务器地址和反向代理配置");
    }

    List<DvrEntry> dvrEntries() throws IOException {
        Map<String, DvrEntry> byUuid = new LinkedHashMap<>();
        loadDvrGrid("api/dvr/entry/grid_upcoming", "读取预约录像", byUuid, false);
        loadDvrGrid("api/dvr/entry/grid_finished", "读取已完成录像", byUuid, true);
        return new ArrayList<>(byUuid.values());
    }

    private void loadDvrGrid(String path, String operation, Map<String, DvrEntry> out, boolean finishedGrid)
            throws IOException {
        JSONObject response;
        try {
            response = readJson(base.resolve(path + "?start=0&limit=200&sort=start&dir=DESC"), operation);
        } catch (HttpFailure failure) {
            if (failure.status == 403 || failure.unsupported()) return;
            throw failure;
        }
        JSONArray rows = entries(response, operation);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String uuid = text(row, "uuid");
            if (uuid.isEmpty() || !PATH_ID.matcher(uuid).matches() || out.containsKey(uuid)) continue;
            String schedStatus = text(row, "sched_status").toLowerCase(Locale.ROOT);
            String statusText = text(row, "status");
            boolean isRec = "recording".equals(schedStatus);
            boolean isFin = finishedGrid || "completed".equals(schedStatus);
            boolean isSched = !isRec && !isFin && ("scheduled".equals(schedStatus) || !finishedGrid);
            String broadcast = text(row, "broadcast");
            if ("0".equals(broadcast)) broadcast = "";
            String title = text(row, "disp_title");
            if (title.isEmpty()) title = text(row, "title");
            String desc = text(row, "disp_description");
            if (desc.isEmpty()) desc = text(row, "disp_subtitle");
            String chName = text(row, "channelname");
            String chId = text(row, "channel");
            long start = row.optLong("start", 0L);
            long stop = row.optLong("stop", 0L);
            out.put(uuid, new DvrEntry(
                    uuid,
                    broadcast,
                    chId,
                    chName,
                    title.isEmpty() ? "未命名录像" : title,
                    desc,
                    statusText,
                    start,
                    stop,
                    isRec,
                    isFin,
                    isSched));
        }
    }

    String createDvrByEvent(String eventId) throws IOException {
        if (eventId == null || !PATH_ID.matcher(eventId).matches()) {
            throw new IOException("该节目来自外部 EPG，无法使用 Tvheadend 服务端录制");
        }
        URI uri = base.resolve("api/dvr/entry/create_by_event?event_id=" + encode(eventId) + "&config_uuid=");
        JSONObject response = readJson(uri, "创建服务端录制");
        JSONArray arr = response.optJSONArray("uuid");
        if (arr != null && arr.length() > 0) {
            return arr.optString(0, "");
        }
        return text(response, "uuid");
    }

    void cancelDvrEntry(String uuid) throws IOException {
        if (uuid == null || !PATH_ID.matcher(uuid).matches()) {
            throw new IOException("录像标识无效");
        }
        try {
            request(base.resolve("api/dvr/entry/cancel?uuid=" + encode(uuid)), "取消服务端录制", JSON_LIMIT);
        } catch (HttpFailure failure) {
            if (failure.status == 400 || failure.unsupported()) {
                request(base.resolve("api/dvr/entry/remove?uuid=" + encode(uuid)), "删除服务端录制", JSON_LIMIT);
            } else {
                throw failure;
            }
        }
    }

    Stream dvrStream(String uuid) throws IOException {
        if (uuid == null || !PATH_ID.matcher(uuid).matches()) {
            throw new IOException("录像标识无效，无法播放");
        }
        String path = "dvrfile/" + uuid;
        URI direct = base.resolve(path);
        URI playlist = base.resolve("play/ticket/" + path + "?playlist=m3u");
        String content;
        try {
            content = request(playlist, "获取录像播放凭据", PLAYLIST_LIMIT);
        } catch (HttpFailure failure) {
            if (basicAuthorization == null && failure.unsupported()) return new Stream(direct);
            throw failure;
        }
        for (String line : content.split("\\r?\\n")) {
            line = line.trim();
            if (line.isEmpty() || line.charAt(0) == '#' || line.charAt(0) == '\ufeff') continue;
            try {
                URI reference = new URI(line);
                URI target = playlist.resolve(reference);
                if (line.startsWith("dvrfile/")) target = base.resolve(reference);
                if (!sameOrigin(direct, target) || target.getRawUserInfo() != null || target.getRawFragment() != null
                        || !direct.getPath().equals(target.getPath())) continue;
                String rawQuery = target.getRawQuery();
                if (rawQuery == null) continue;
                for (String parameter : rawQuery.split("&")) {
                    if (!parameter.startsWith("ticket=")) continue;
                    String ticket = URLDecoder.decode(parameter.substring(7), "UTF-8");
                    if (TICKET.matcher(ticket).matches()) {
                        return new Stream(URI.create(direct.toASCIIString() + "?ticket=" + ticket));
                    }
                }
            } catch (URISyntaxException | IllegalArgumentException invalidUrl) {
                // Continue looking for usable ticket URL
            }
        }
        if (basicAuthorization == null) return new Stream(direct);
        throw new IOException("服务器未返回录像的有效播放凭据");
    }

    private interface RowReader {
        void read(JSONObject row) throws IOException;
    }

    private void readPages(String path, String query, String totalKey, String operation, RowReader reader)
            throws IOException {
        int offset = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            URI uri = base.resolve(path + "?start=" + offset + "&limit=" + PAGE_SIZE + query);
            JSONObject response = readJson(uri, operation);
            JSONArray rows = entries(response, operation);
            int count = rows.length();
            if (count == 0) return;
            for (int i = 0; i < count; i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) throw invalidResponse(operation);
                reader.read(row);
            }
            offset += count;
            long total = response.optLong(totalKey, -1);
            if (total >= 0 ? offset >= total : count < PAGE_SIZE) return;
        }
        throw new IOException(operation + "失败，服务器返回的分页数量过多");
    }

    private JSONObject readJson(URI uri, String operation) throws IOException {
        String body = request(uri, operation, JSON_LIMIT);
        try {
            return new JSONObject(body);
        } catch (JSONException failure) {
            throw invalidResponse(operation);
        }
    }

    private static JSONArray entries(JSONObject response, String operation) throws IOException {
        JSONArray rows = response.optJSONArray("entries");
        if (rows == null) throw invalidResponse(operation);
        return rows;
    }

    private String request(URI uri, String operation, int sizeLimit) throws IOException {
        return new String(requestBytes(uri, operation, sizeLimit), StandardCharsets.UTF_8);
    }

    private byte[] requestBytes(URI uri, String operation, int sizeLimit) throws IOException {
        String authorization = basicAuthorization;
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) uri.toURL().openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(10000);
                connection.setRequestProperty("User-Agent", "TvH-TV/1.0");
                if (authorization != null) connection.setRequestProperty("Authorization", authorization);
                int status = connection.getResponseCode();
                if (status == 401 && attempt == 0 && basicAuthorization != null) {
                    String digest = digestAuthorization(uri, connection);
                    if (digest != null) {
                        authorization = digest;
                        continue;
                    }
                }
                if (status < 200 || status >= 300) throw new HttpFailure(operation, status);
                try (InputStream input = connection.getInputStream()) {
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int length;
                    while ((length = input.read(buffer)) != -1) {
                        if (length > sizeLimit - body.size()) {
                            throw invalidResponse(operation);
                        }
                        body.write(buffer, 0, length);
                    }
                    return body.toByteArray();
                }
            } catch (HttpFailure | InvalidResponse failure) {
                throw failure;
            } catch (IOException failure) {
                throw new IOException(operation + "失败，请检查网络连接和服务器地址", failure);
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        throw new HttpFailure(operation, 401);
    }

    private String digestAuthorization(URI uri, HttpURLConnection connection) {
        List<Map<String, String>> challenges = new ArrayList<>();
        for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) {
            if (!"WWW-Authenticate".equalsIgnoreCase(header.getKey())) continue;
            for (String value : header.getValue()) {
                Matcher parts = AUTH_PART.matcher(value);
                Map<String, String> digest = null;
                while (parts.find()) {
                    String scheme = parts.group(1);
                    String key = parts.group(2).toLowerCase(Locale.ROOT);
                    String quoted = parts.group(3);
                    if (scheme != null) {
                        digest = scheme.equalsIgnoreCase("Digest") ? new HashMap<>() : null;
                        if (digest != null) challenges.add(digest);
                    }
                    if (digest != null) {
                        digest.put(key, quoted == null ? parts.group(4) : quoted.replaceAll("\\\\(.)", "$1"));
                    }
                }
            }
        }
        for (String algorithm : new String[]{"SHA-512-256", "SHA-256", "MD5"}) {
            for (Map<String, String> challenge : challenges) {
                String offered = challenge.get("algorithm");
                if (offered == null) offered = "MD5";
                if (!algorithm.equalsIgnoreCase(offered)) continue;
                String authorization = digestAuthorization(uri, challenge, algorithm);
                if (authorization != null) return authorization;
            }
        }
        return null;
    }

    private String digestAuthorization(URI uri, Map<String, String> challenge, String algorithm) {
        String realm = challenge.get("realm");
        String nonce = challenge.get("nonce");
        String qop = challenge.get("qop");
        if (realm == null || nonce == null || !supportsAuthQop(qop)) return null;
        try {
            MessageDigest hash = MessageDigest.getInstance(algorithm.equals("SHA-512-256") ? "SHA-512/256" : algorithm);
            String target = uri.getRawPath();
            if (uri.getRawQuery() != null) target += "?" + uri.getRawQuery();
            String a1 = digestHex(hash, config.user + ":" + realm + ":" + config.password);
            String a2 = digestHex(hash, "GET:" + target);
            String count = "00000001";
            String cnonce = UUID.randomUUID().toString().replace("-", "");
            String response = digestHex(hash, a1 + ":" + nonce + ":" + count + ":" + cnonce + ":auth:" + a2);
            String header = "Digest username=" + quote(config.user) + ", realm=" + quote(realm)
                    + ", nonce=" + quote(nonce) + ", uri=" + quote(target) + ", algorithm=" + algorithm
                    + ", response=" + quote(response) + ", qop=auth, nc=" + count + ", cnonce=" + quote(cnonce);
            String opaque = challenge.get("opaque");
            return opaque == null ? header : header + ", opaque=" + quote(opaque);
        } catch (NoSuchAlgorithmException unavailable) {
            return null;
        }
    }

    private static boolean supportsAuthQop(String qop) {
        if (qop == null) return false;
        for (String option : qop.split(",")) {
            if (option.trim().equalsIgnoreCase("auth")) return true;
        }
        return false;
    }

    private static String digestHex(MessageDigest hash, String value) {
        byte[] bytes = hash.digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hex.append(Character.forDigit((b & 0xff) >>> 4, 16));
            hex.append(Character.forDigit(b & 0xf, 16));
        }
        return hex.toString();
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String text(JSONObject row, String key) {
        return row.isNull(key) ? "" : row.optString(key);
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String normalizeAddress(String address) {
        if (address == null || address.trim().isEmpty()) throw new IllegalArgumentException("请输入服务器地址");
        String value = address.trim();
        boolean bare = !value.contains("://");
        try {
            URI uri = new URI(bare ? "http://" + value : value);
            String scheme = uri.getScheme();
            int port = uri.getPort();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getRawAuthority().endsWith(":")
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || port == 0 || port > 65535) {
                throw new URISyntaxException(value, "Invalid server URL");
            }
            String path = uri.getRawPath();
            String lowerPath = path.toLowerCase(Locale.ROOT);
            if (lowerPath.contains("//") || lowerPath.contains("%2f") || lowerPath.contains("%5c")
                    || lowerPath.contains("%25")) {
                throw new URISyntaxException(value, "Invalid encoded path separator");
            }
            for (String segment : uri.getPath().split("/")) {
                if (segment.equals(".") || segment.equals("..") || segment.indexOf('\\') >= 0
                        || segment.indexOf(';') >= 0 || segment.indexOf('?') >= 0 || segment.indexOf('#') >= 0
                        || segment.indexOf('\0') >= 0) {
                    throw new URISyntaxException(value, "Invalid path segment");
                }
            }
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            String authority = uri.getRawAuthority();
            if (bare && port == -1) authority += ":9981";
            return new URI(scheme.toLowerCase(Locale.ROOT) + "://" + authority + path).toASCIIString();
        } catch (URISyntaxException failure) {
            throw new IllegalArgumentException("请输入有效的服务器地址，例如 192.168.1.2:9981 或 https://tv.example.com/tv");
        }
    }

    private static boolean sameOrigin(URI first, URI second) {
        return first.getScheme().equalsIgnoreCase(second.getScheme())
                && first.getHost().equalsIgnoreCase(second.getHost())
                && effectivePort(first) == effectivePort(second);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static InvalidResponse invalidResponse(String operation) {
        return new InvalidResponse(operation + "失败，服务器响应格式不正确或数据量过大");
    }

    private static final class InvalidResponse extends IOException {
        InvalidResponse(String message) {
            super(message);
        }
    }

    private static final class HttpFailure extends IOException {
        final int status;

        HttpFailure(String operation, int status) {
            super(operation + "失败，" + statusMessage(status));
            this.status = status;
        }

        boolean unsupported() {
            return status == 404 || status == 405 || status == 501;
        }

        private static String statusMessage(int status) {
            if (status == 401) return "请检查用户名、密码和服务器认证设置（HTTP 401）";
            if (status == 403) return "账号权限不足（HTTP 403）";
            if (status >= 300 && status < 400) return "服务器要求重定向，请填写最终服务器地址（HTTP " + status + "）";
            return "服务器返回 HTTP " + status;
        }
    }
}
