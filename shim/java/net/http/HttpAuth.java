package java.net.http;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.Authenticator;
import java.net.InetAddress;
import java.net.PasswordAuthentication;
import java.net.URI;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/** Per-client HTTP authentication; never changes Authenticator.setDefault or global credentials. */
final class HttpAuth {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<Authenticator, Map<String, Integer>> NONCES = new WeakHashMap<Authenticator, Map<String, Integer>>();
    private HttpAuth() { }

    /** null means unsupported challenge or the authenticator declined to supply credentials. */
    static String header(Authenticator authenticator, URI target, int status, String challenge, String method) throws IOException {
        return header(authenticator, target, target, status, challenge, method, false);
    }
    static String header(Authenticator authenticator, URI target, URI credentialTarget, int status, String challenge, String method) throws IOException {
        return header(authenticator, target, credentialTarget, status, challenge, method, false);
    }
    // Force the reflective Android fallback only in the host compatibility regression.
    static String header(Authenticator authenticator, URI target, int status, String challenge, String method, boolean forceFallback) throws IOException {
        return header(authenticator, target, target, status, challenge, method, forceFallback);
    }
    private static String header(Authenticator authenticator, URI target, URI credentialTarget, int status, String challenge,
            String method, boolean forceFallback) throws IOException {
        Objects.requireNonNull(authenticator); Objects.requireNonNull(target); Objects.requireNonNull(method);
        if (challenge == null || !(status == 401 || status == 407)) return null;
        List<Challenge> choices = parseChallenges(challenge);
        Challenge selected = null;
        for (Challenge candidate : choices) {
            if (candidate.scheme.equalsIgnoreCase("Digest") && digestAlgorithm(candidate.parameters.get("algorithm")) != null
                    && candidate.parameters.get("nonce") != null && supportsQop(candidate.parameters.get("qop"))) { selected = candidate; break; }
        }
        if (selected == null) for (Challenge candidate : choices) {
            if (candidate.scheme.equalsIgnoreCase("Basic")) { selected = candidate; break; }
        }
        if (selected == null) return null;
        String realm = selected.parameters.containsKey("realm") ? selected.parameters.get("realm") : "";
        PasswordAuthentication credentials = credentials(authenticator, credentialTarget, status, realm, selected.scheme.toLowerCase(Locale.US), forceFallback);
        if (credentials == null) return null;
        char[] password = credentials.getPassword().clone();
        try {
            Charset charset = "UTF-8".equalsIgnoreCase(selected.parameters.get("charset")) ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1;
            if (selected.scheme.equalsIgnoreCase("Basic")) {
                if (credentials.getUserName().indexOf(':') >= 0) throw new IOException("Basic username contains colon");
                byte[] bytes = (credentials.getUserName() + ":" + new String(password)).getBytes(charset);
                try { return "Basic " + Base64.getEncoder().encodeToString(bytes); }
                finally { java.util.Arrays.fill(bytes, (byte) 0); }
            }
            return digest(authenticator, target, credentialTarget, status, selected, method, credentials.getUserName(), password, charset);
        } finally { java.util.Arrays.fill(password, '\0'); }
    }
    private static PasswordAuthentication credentials(Authenticator authenticator, URI target, int status,
            String realm, String scheme, boolean fallback) throws IOException {
        int port = target.getPort() == -1 ? ("https".equalsIgnoreCase(target.getScheme()) ? 443 : 80) : target.getPort();
        Authenticator.RequestorType type = status == 407 ? Authenticator.RequestorType.PROXY : Authenticator.RequestorType.SERVER;
        try {
            if (!fallback) {
                try {
                    Method instance = Authenticator.class.getMethod("requestPasswordAuthenticationInstance", String.class, InetAddress.class,
                            int.class, String.class, String.class, String.class, URL.class, Authenticator.RequestorType.class);
                    return (PasswordAuthentication) instance.invoke(authenticator, target.getHost(), null, port,
                            target.getScheme(), realm, scheme, target.toURL(), type);
                } catch (NoSuchMethodException absent) { /* Android uses the protected per-instance state below. */ }
            }
            String[] names = { "requestingHost", "requestingSite", "requestingPort", "requestingProtocol",
                    "requestingPrompt", "requestingScheme", "requestingURL", "requestingAuthType" };
            Object[] values = { target.getHost(), null, Integer.valueOf(port), target.getScheme(), realm, scheme, target.toURL(), type };
            synchronized (authenticator) {
                Field[] fields = new Field[names.length]; Object[] previous = new Object[names.length];
                for (int i = 0; i < names.length; i++) {
                    fields[i] = Authenticator.class.getDeclaredField(names[i]); fields[i].setAccessible(true); previous[i] = fields[i].get(authenticator);
                }
                Method getter = Authenticator.class.getDeclaredMethod("getPasswordAuthentication"); getter.setAccessible(true);
                try {
                    for (int i = 0; i < fields.length; i++) fields[i].set(authenticator, values[i]);
                    return (PasswordAuthentication) getter.invoke(authenticator);
                } finally { for (int i = 0; i < fields.length; i++) fields[i].set(authenticator, previous[i]); }
            }
        } catch (InvocationTargetException wrapper) {
            Throwable error = wrapper.getCause();
            if (error instanceof RuntimeException) throw (RuntimeException) error;
            if (error instanceof Error) throw (Error) error;
            throw new IOException("Authenticator callback failed", error);
        } catch (ReflectiveOperationException | SecurityException inaccessible) {
            throw new UnsupportedOperationException("This runtime cannot access a per-client Authenticator without changing the global default", inaccessible);
        } catch (RuntimeException inaccessible) {
            if (inaccessible.getClass().getName().equals("java.lang.reflect.InaccessibleObjectException"))
                throw new UnsupportedOperationException("This runtime blocks per-client Authenticator access", inaccessible);
            throw inaccessible;
        }
    }
    private static boolean supportsQop(String qop) {
        if (qop == null) return true;
        for (String choice : qop.split(",")) if (choice.trim().equalsIgnoreCase("auth")) return true;
        return false;
    }
    private static String digestAlgorithm(String algorithm) {
        String selected = algorithm == null ? "MD5" : algorithm.toUpperCase(Locale.US);
        if (selected.endsWith("-SESS")) selected = selected.substring(0, selected.length() - 5);
        if (selected.equals("MD5") || selected.equals("SHA-256")) return selected;
        if (selected.equals("SHA-512-256")) return "SHA-512/256";
        return null;
    }
    private static String digest(Authenticator authenticator, URI target, URI credentialTarget, int status, Challenge challenge, String method,
            String user, char[] password, Charset charset) throws IOException {
        Map<String, String> parameters = challenge.parameters;
        String realm = parameters.containsKey("realm") ? parameters.get("realm") : "";
        String nonce = parameters.get("nonce"), suppliedAlgorithm = parameters.get("algorithm");
        String algorithm = digestAlgorithm(suppliedAlgorithm);
        URI ascii = URI.create(target.toASCIIString());
        String path = ascii.getRawPath();
        if (path == null || path.length() == 0) path = "/";
        if (ascii.getRawQuery() != null) path += "?" + ascii.getRawQuery();
        String requestTarget = "CONNECT".equals(method) ? authority(target) : status == 407
                ? target.getScheme().toLowerCase(Locale.US) + "://" + authority(target) + path : path;
        byte[] random = new byte[16]; RANDOM.nextBytes(random); String cnonce = hex(random);
        String ha1 = hash(algorithm, user + ":" + realm + ":" + new String(password), charset);
        boolean session = suppliedAlgorithm != null && suppliedAlgorithm.toLowerCase(Locale.US).endsWith("-sess");
        if (session) ha1 = hash(algorithm, ha1 + ":" + nonce + ":" + cnonce, StandardCharsets.ISO_8859_1);
        String ha2 = hash(algorithm, method + ":" + requestTarget, StandardCharsets.ISO_8859_1);
        String qop = parameters.get("qop"), nc = "";
        String response;
        if (qop != null) {
            int count;
            synchronized (NONCES) {
                Map<String, Integer> counts = NONCES.get(authenticator);
                if (counts == null) { counts = new LinkedHashMap<String, Integer>(); NONCES.put(authenticator, counts); }
                String key = credentialTarget.getScheme() + "://" + authority(credentialTarget) + ":" + realm + ":" + nonce;
                Integer old = counts.get(key); count = old == null ? 1 : old.intValue() + 1;
                if (counts.size() >= 64 && !counts.containsKey(key)) counts.clear();
                counts.put(key, Integer.valueOf(count));
            }
            nc = String.format(Locale.US, "%08x", count);
            response = hash(algorithm, ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":auth:" + ha2, StandardCharsets.ISO_8859_1);
        } else response = hash(algorithm, ha1 + ":" + nonce + ":" + ha2, StandardCharsets.ISO_8859_1);
        boolean userhash = "true".equalsIgnoreCase(parameters.get("userhash"));
        String username = userhash ? hash(algorithm, user + ":" + realm, charset) : user;
        StringBuilder header = new StringBuilder("Digest username=").append(quote(username)).append(", realm=").append(quote(realm))
                .append(", nonce=").append(quote(nonce)).append(", uri=").append(quote(requestTarget))
                .append(", response=").append(quote(response)).append(", algorithm=").append(suppliedAlgorithm == null ? "MD5" : suppliedAlgorithm);
        if (parameters.containsKey("opaque")) header.append(", opaque=").append(quote(parameters.get("opaque")));
        if (qop != null) header.append(", qop=auth, nc=").append(nc).append(", cnonce=").append(quote(cnonce));
        else if (session) header.append(", cnonce=").append(quote(cnonce));
        if (userhash) header.append(", userhash=true");
        return header.toString();
    }
    private static String authority(URI target) {
        String host = target.getHost(); if (host.indexOf(':') >= 0 && !host.startsWith("[")) host = "[" + host + "]";
        int port = target.getPort() == -1 ? ("https".equalsIgnoreCase(target.getScheme()) ? 443 : 80) : target.getPort();
        return host + ":" + port;
    }
    private static String hash(String algorithm, String value, Charset charset) throws IOException {
        byte[] input = value.getBytes(charset);
        try { return hex(MessageDigest.getInstance(algorithm).digest(input)); }
        catch (NoSuchAlgorithmException unsupported) { throw new UnsupportedOperationException("Digest algorithm unavailable: " + algorithm, unsupported); }
        finally { java.util.Arrays.fill(input, (byte) 0); }
    }
    private static String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) { value.append(Character.forDigit((b >>> 4) & 15, 16)); value.append(Character.forDigit(b & 15, 16)); }
        return value.toString();
    }
    private static String quote(String value) throws IOException {
        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\0') >= 0) throw new IOException("Invalid authentication parameter");
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    private static final class Challenge {
        final String scheme;
        final Map<String, String> parameters = new LinkedHashMap<String, String>();
        Challenge(String scheme) { this.scheme = scheme; }
    }
    private static List<Challenge> parseChallenges(String input) throws IOException {
        List<String> parts = new ArrayList<String>(); StringBuilder part = new StringBuilder(); boolean quoted = false, escaped = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') throw new IOException("Invalid authentication challenge");
            if (escaped) { part.append(c); escaped = false; }
            else if (quoted && c == '\\') { part.append(c); escaped = true; }
            else if (c == '"') { part.append(c); quoted = !quoted; }
            else if (c == ',' && !quoted) { parts.add(part.toString().trim()); part.setLength(0); }
            else part.append(c);
        }
        if (quoted || escaped) throw new IOException("Malformed quoted authentication challenge");
        parts.add(part.toString().trim());
        List<Challenge> result = new ArrayList<Challenge>();
        Challenge challenge = null;
        for (String token : parts) {
            if (token.isEmpty()) continue;
            int split = 0;
            while (split < token.length() && token.charAt(split) != '=' && !Character.isWhitespace(token.charAt(split))) split++;
            int valueStart = split;
            while (valueStart < token.length() && Character.isWhitespace(token.charAt(valueStart))) valueStart++;
            boolean parameter = valueStart < token.length() && token.charAt(valueStart) == '=';
            if (challenge == null || !parameter) {
                challenge = new Challenge(token.substring(0, split));
                result.add(challenge);
                partsToParameter(challenge, token.substring(valueStart).trim());
            } else {
                partsToParameter(challenge, token);
            }
        }
        return result;
    }
    private static void partsToParameter(Challenge challenge, String item) throws IOException {
        if (item.isEmpty()) return;
        int equals = item.indexOf('='); if (equals < 1) return;
        String name = item.substring(0, equals).trim().toLowerCase(Locale.US), value = item.substring(equals + 1).trim();
        if (value.startsWith("\"")) {
            if (value.length() < 2 || !value.endsWith("\"")) throw new IOException("Malformed authentication parameter");
            StringBuilder decoded = new StringBuilder();
            for (int i = 1; i < value.length() - 1; i++) { char c = value.charAt(i); if (c == '\\' && i + 1 < value.length() - 1) c = value.charAt(++i); decoded.append(c); }
            value = decoded.toString();
        }
        if (challenge.parameters.put(name, value) != null) throw new IOException("Duplicate authentication parameter");
    }
}
