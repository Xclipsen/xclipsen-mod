package de.xclipsen.loader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

/** Talks to the release endpoints of the mod backend and checks downloads against the built-in signing key. */
final class ReleaseClient {
	static final String DEFAULT_BACKEND = "https://api.xclipsen.de";
	/**
	 * Backend origin; {@code -Dxclipsen.loader.backend=http://127.0.0.1:8765} points a test instance at a local
	 * backend. Downloads are still checked against the built-in signing key.
	 */
	static final String BACKEND = System.getProperty("xclipsen.loader.backend", DEFAULT_BACKEND).replaceAll("/+$", "");
	/** Ed25519 public key (SPKI DER) of the release signing key; the private key never leaves lab, ionos and netcup. */
	private static final String SIGNING_PUBLIC_KEY = "MCowBQYDK2VwAyEA3jbGYd2lLXnG3gWKTAPytoQpkbJFCMgrKDtvarGaMg8=";
	private static final long MAX_MANIFEST_BYTES = 16 * 1024;
	private static final long MAX_JAR_BYTES = 32L * 1024 * 1024;
	private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
	private static final Pattern SIGNATURE = Pattern.compile("[A-Za-z0-9_-]{86}");
	private static final Pattern DOWNLOAD_PATH = Pattern.compile("/api/releases/download\\?[A-Za-z0-9_.%=&+-]{1,200}");

	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(3))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
	private final String userAgent;

	ReleaseClient(String loaderVersion) {
		this.userAgent = "xclipsen-loader/" + loaderVersion;
	}

	record Build(String version, String minecraft, String sha256, long size, String signature, String download, String note) {
	}

	static final class PrivateChannelDenied extends IOException {
		PrivateChannelDenied(String message) {
			super(message);
		}
	}

	/** The build [channel] points to, or null when the channel has none for this Minecraft version. */
	Build manifest(String channel, String minecraft, String loaderVersion, String credential, Duration timeout) throws IOException, InterruptedException {
		String query = "channel=" + encode(channel) + "&minecraft=" + encode(minecraft) + "&loader=" + encode(loaderVersion);
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BACKEND + "/api/releases/manifest?" + query))
				.timeout(timeout)
				.header("Accept", "application/json")
				.header("User-Agent", userAgent)
				.GET();
		if (credential != null) request.header("Authorization", "Bearer " + credential);
		HttpResponse<InputStream> response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
		byte[] body;
		try (InputStream input = response.body()) {
			body = input.readNBytes((int) MAX_MANIFEST_BYTES + 1);
		}
		if (response.statusCode() == 404) return null;
		if (response.statusCode() == 401 || response.statusCode() == 403) throw new PrivateChannelDenied("HTTP " + response.statusCode());
		if (response.statusCode() != 200) throw new IOException("Manifest HTTP " + response.statusCode());
		if (body.length > MAX_MANIFEST_BYTES) throw new IOException("Manifest too large");

		Map<String, Object> json = Json.parseObject(new String(body, StandardCharsets.UTF_8));
		Build build = new Build(
				LoaderFiles.safe(Json.string(json, "version")),
				Json.string(json, "minecraft"),
				Json.string(json, "sha256"),
				Json.number(json, "size", -1),
				Json.string(json, "signature"),
				Json.string(json, "download"),
				Json.string(json, "note"));
		if (build.version() == null || !minecraft.equals(build.minecraft())
				|| build.sha256() == null || !SHA256.matcher(build.sha256()).matches()
				|| build.signature() == null || !SIGNATURE.matcher(build.signature()).matches()
				|| build.size() <= 0 || build.size() > MAX_JAR_BYTES
				|| build.download() == null || !DOWNLOAD_PATH.matcher(build.download()).matches()) {
			throw new IOException("Invalid manifest");
		}
		return build;
	}

	/** Downloads [build] to [target] (a temporary file) and checks size, SHA-256 and signature. */
	void download(Build build, Path target, String credential) throws IOException, InterruptedException {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BACKEND + build.download()))
				.timeout(Duration.ofMinutes(2))
				.header("User-Agent", userAgent)
				.GET();
		if (credential != null) request.header("Authorization", "Bearer " + credential);
		HttpResponse<InputStream> response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream input = response.body()) {
			if (response.statusCode() != 200) throw new IOException("Download HTTP " + response.statusCode());
			long total = 0;
			try (OutputStream output = Files.newOutputStream(target)) {
				byte[] buffer = new byte[64 * 1024];
				int count;
				while ((count = input.read(buffer)) >= 0) {
					total += count;
					if (total > build.size()) throw new IOException("Download larger than announced");
					output.write(buffer, 0, count);
				}
			}
			if (total != build.size()) throw new IOException("Download size mismatch");
		}
		verify(target, build.sha256(), build.signature());
	}

	/** Checks a JAR against its SHA-256 (hex) and Ed25519 signature (base64url) over the whole file. */
	static void verify(Path jar, String sha256, String signature) throws IOException {
		if (sha256 == null || signature == null || !SIGNATURE.matcher(signature).matches()) throw new IOException("Missing signature");
		byte[] bytes = Files.readAllBytes(jar);
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
			if (!MessageDigest.isEqual(digest, HexFormat.of().parseHex(sha256))) throw new IOException("SHA-256 mismatch");
			PublicKey key = KeyFactory.getInstance("Ed25519")
					.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(SIGNING_PUBLIC_KEY)));
			Signature verifier = Signature.getInstance("Ed25519");
			verifier.initVerify(key);
			verifier.update(bytes);
			if (!verifier.verify(Base64.getUrlDecoder().decode(signature))) throw new IOException("Invalid signature");
		} catch (GeneralSecurityException | IllegalArgumentException e) {
			throw new IOException("Signature check failed: " + e.getMessage(), e);
		}
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}
}
