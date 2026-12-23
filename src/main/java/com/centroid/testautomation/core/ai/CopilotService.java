package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.config.ConfigManager;
import com.microsoft.copilot.CopilotClient;
import com.microsoft.copilot.CopilotSession;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateAdvanceParams;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateBeginParamsGitHub;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateCancelParams;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateStep;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateStepCompleted;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateStepDeviceCode;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateStepFailed;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateStepOpenUrl;
import com.microsoft.copilot.generated.rpc.AccountAuthenticateStepPlaintextConsentRequired;
import com.microsoft.copilot.generated.rpc.AuthenticateMethod;
import com.microsoft.copilot.rpc.BlobAttachment;
import com.microsoft.copilot.rpc.CopilotClientMode;
import com.microsoft.copilot.rpc.CopilotClientOptions;
import com.microsoft.copilot.rpc.CreateSessionOptions;
import com.microsoft.copilot.rpc.MessageAttachment;
import com.microsoft.copilot.rpc.MessageOptions;
import com.microsoft.copilot.rpc.PermissionRequestResult;
import com.microsoft.copilot.rpc.SessionPermissionOptions;
import com.microsoft.copilot.rpc.SessionToolOptions;
import com.microsoft.copilot.rpc.SystemMessageConfig;
import com.microsoft.copilot.SystemMessageMode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The GitHub Copilot SDK for Java (the {@code copilot} AI provider). The SDK starts the Copilot CLI it bundles
 * (the {@code copilot-sdk-runtime} jar) as a child process and talks to it; sign-in is the CLI's own device-code flow, so no
 * OAuth app or client id is needed, and the credential is kept by the CLI, never by this project and never sent to the page.
 *
 * <p>This is a coding agent underneath, so every session here is locked down: no tools at all, every permission request
 * refused, and an empty working folder. It is used only to answer one question with text.
 */
public final class CopilotService {

    /** A model Copilot offers; {@code vision} when it can read pictures. */
    public record ModelInfo(String id, boolean vision) {
    }

    /** Whether someone is signed in to Copilot on this computer, and who. */
    public record Status(boolean signedIn, String login, String message) {
    }

    /** What the user must do to finish signing in: open {@code verificationUri} and type {@code userCode}. */
    public record DeviceCode(String userCode, String verificationUri, int expiresInSeconds) {
    }

    /** The outcome of the sign-in in progress: {@code none}, {@code pending}, {@code done} or {@code failed}. */
    public record SignIn(String state, String message) {
    }

    private static final Logger LOG = LoggerFactory.getLogger(CopilotService.class);

    private static CopilotService instance;

    public static synchronized CopilotService get() {
        if (instance == null) {
            instance = new CopilotService();
            Runtime.getRuntime().addShutdownHook(new Thread(instance::close, "copilot-sdk-close"));
        }
        return instance;
    }

    private CopilotClient client;
    private Path workDir;
    private volatile String flowId;
    private volatile SignIn signIn = new SignIn("none", "");

    private CopilotService() {
    }

    // ---- the client ----

    private synchronized CopilotClient client() throws Exception {
        if (client == null) {
            if (workDir == null) {
                workDir = Files.createTempDirectory("ta-copilot-");
            }
            CopilotClient c = new CopilotClient(new CopilotClientOptions().setMode(CopilotClientMode.CODING_AGENT));
            c.start().get(60, TimeUnit.SECONDS);
            client = c;
        }
        return client;
    }

    public synchronized void close() {
        try {
            if (client != null) {
                client.close();
            }
        } catch (Exception e) {
            // shutting down
        } finally {
            client = null;
        }
        try {
            if (workDir != null) {
                try (var walk = Files.walk(workDir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                }
                workDir = null;
            }
        } catch (Exception e) {
            // a leftover temporary folder is harmless
        }
    }

    // ---- who is signed in ----

    public Status status() {
        try {
            var s = client().getAuthStatus().get(30, TimeUnit.SECONDS);
            LOG.info("Copilot auth status: authenticated={} type={} login={} message={}", s.isAuthenticated(), s.getAuthType(), s.getLogin(), s.getStatusMessage());
            if (s.isAuthenticated()) {
                return new Status(true, s.getLogin() == null ? "" : s.getLogin(), "");
            }
            return new Status(false, "", s.getStatusMessage() == null ? "Not signed in to GitHub Copilot." : s.getStatusMessage());
        } catch (Exception e) {
            return new Status(false, "", "Copilot could not be started: " + root(e));
        }
    }

    // ---- sign-in (the CLI's device-code flow) ----

    /** Starts the device sign-in; the page shows the code and the address, then polls {@link #signInState()}. */
    public synchronized DeviceCode startSignIn() throws Exception {
        cancelSignIn();
        var rpc = client().getRpc().account.authenticate;
        var begin = rpc.begin(AccountAuthenticateBeginParamsGitHub.builder().method(AuthenticateMethod.DEVICE_CODE).build()).get(30, TimeUnit.SECONDS);
        String id = begin.flowId();
        AccountAuthenticateStep step = rpc.advance(AccountAuthenticateAdvanceParams.builder().flowId(id).build()).get(30, TimeUnit.SECONDS);
        if (step instanceof AccountAuthenticateStepDeviceCode dc) {
            flowId = id;
            signIn = new SignIn("pending", "Waiting for you to approve on GitHub");
            waitInBackground(id);
            return new DeviceCode(dc.getUserCode(), dc.getVerificationUri(), dc.getExpiresIn() == null ? 900 : dc.getExpiresIn().intValue());
        }
        if (step instanceof AccountAuthenticateStepCompleted) {
            signIn = new SignIn("done", "");
            throw new IllegalStateException("Already signed in to GitHub Copilot.");
        }
        if (step instanceof AccountAuthenticateStepFailed f) {
            throw new IllegalStateException("GitHub Copilot sign-in failed: " + f.getMessage());
        }
        if (step instanceof AccountAuthenticateStepOpenUrl) {
            throw new IllegalStateException("Copilot asked for a browser sign-in instead of a device code; update the SDK or sign in with the Copilot CLI.");
        }
        throw new IllegalStateException("Copilot gave an unexpected sign-in step.");
    }

    /**
     * Waits for the user's approval on its own thread. The waiting advance carries the flow id only: {@code allowPlaintext}
     * answers a consent request, and the CLI rejects it when it has not asked. A device-code step again means not approved yet.
     */
    private void waitInBackground(String id) {
        Thread t = new Thread(() -> {
            try {
                var rpc = client().getRpc().account.authenticate;
                var waiting = AccountAuthenticateAdvanceParams.builder().flowId(id).build();
                AccountAuthenticateStep step = rpc.advance(waiting).get(20, TimeUnit.MINUTES);
                while (step instanceof AccountAuthenticateStepDeviceCode dc && id.equals(flowId)) {
                    Thread.sleep(1000L * (dc.getInterval() == null ? 5 : Math.max(1, dc.getInterval().intValue())));
                    step = rpc.advance(waiting).get(20, TimeUnit.MINUTES);
                }
                LOG.info("Copilot sign-in step after approval: {}", step == null ? "none" : step.getClass().getSimpleName());
                if (step instanceof AccountAuthenticateStepPlaintextConsentRequired) {
                    // The CLI found no secure store (keychain) for the credential and asks to keep it in a plain file.
                    if (ConfigManager.getInstance().getBoolean("ai.copilot.allow.plaintext", false)) {
                        step = rpc.advance(AccountAuthenticateAdvanceParams.builder().flowId(id).allowPlaintext(true).build()).get(60, TimeUnit.SECONDS);
                        LOG.info("Copilot sign-in step after plaintext consent: {}", step == null ? "none" : step.getClass().getSimpleName());
                    } else {
                        signIn = new SignIn("failed", "Copilot found no secure place (keychain) to keep the sign-in and asks to store it in a plain file."
                                + " If you accept that, set ai.copilot.allow.plaintext=true and sign in again.");
                        return;
                    }
                }
                if (!id.equals(flowId)) {
                    return; // cancelled or replaced
                }
                if (step instanceof AccountAuthenticateStepCompleted) {
                    signIn = new SignIn("done", "");
                } else if (step instanceof AccountAuthenticateStepFailed f) {
                    LOG.warn("Copilot sign-in failed: {} {}", f.getReason(), f.getMessage());
                    signIn = new SignIn("failed", f.getMessage() == null ? "GitHub did not accept the sign-in." : f.getMessage());
                } else {
                    signIn = new SignIn("failed", "The sign-in did not finish (" + (step == null ? "no answer" : step.getClass().getSimpleName()) + "). Try again.");
                }
            } catch (Exception e) {
                LOG.warn("Copilot sign-in did not finish: {}", root(e));
                if (id.equals(flowId)) {
                    signIn = new SignIn("failed", "The sign-in did not finish: " + root(e));
                }
            }
        }, "copilot-signin");
        t.setDaemon(true);
        t.start();
    }

    public SignIn signInState() {
        return signIn;
    }

    public synchronized void cancelSignIn() {
        String id = flowId;
        flowId = null;
        if (id != null && "pending".equals(signIn.state())) {
            try {
                client().getRpc().account.authenticate.cancel(AccountAuthenticateCancelParams.builder().flowId(id).build()).get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                // the flow is abandoned either way
            }
        }
        signIn = new SignIn("none", "");
    }

    public void signOut() throws Exception {
        cancelSignIn();
        client().getRpc().account.logoutCurrent().get(30, TimeUnit.SECONDS);
        synchronized (this) {
            modelsCache = null; // the next account may be offered other models
        }
    }

    // ---- the models ----

    private List<ModelInfo> modelsCache;

    /** The chat models of the signed-in account. @throws IllegalArgumentException with a reason the page can show */
    public synchronized List<ModelInfo> models() {
        if (modelsCache != null) {
            return modelsCache;
        }
        try {
            List<ModelInfo> out = new ArrayList<>();
            for (var m : client().listModels().get(60, TimeUnit.SECONDS)) {
                boolean vision = m.capabilities() != null && m.capabilities().supports() != null
                        && Boolean.TRUE.equals(m.capabilities().supports().vision());
                out.add(new ModelInfo(m.id(), vision));
            }
            out.sort(Comparator.comparing(ModelInfo::id));
            modelsCache = out;
            return out;
        } catch (Exception e) {
            throw new IllegalArgumentException(root(e).contains("Not authenticated")
                    ? "Sign in to GitHub Copilot to list the available models." : "Copilot could not list the models: " + root(e));
        }
    }

    // ---- one question, one answer ----

    /**
     * Asks {@code model} one question and returns its text answer. Never throws; empty on any failure (not signed in, model
     * not enabled for the account, timeout).
     */
    public Optional<String> ask(String model, String system, String user, List<String> imagesBase64, Duration timeout) {
        CopilotSession session = null;
        try {
            CopilotClient c = client();
            session = c.createSession(new CreateSessionOptions()
                    .setModel(model)
                    .setSystemMessage(new SystemMessageConfig().setMode(SystemMessageMode.REPLACE).setContent(system))
                    .setWorkingDirectory(workDir.toString())
                    .setTools(new SessionToolOptions().setAvailableTools(List.of()))
                    .setPermissions(new SessionPermissionOptions().setOnRequest(
                            (request, invocation) -> CompletableFuture.completedFuture(PermissionRequestResult.reject("Not allowed: this session only answers a question."))))
            ).get(60, TimeUnit.SECONDS);
            MessageOptions msg = new MessageOptions().setPrompt(user);
            if (imagesBase64 != null && !imagesBase64.isEmpty()) {
                List<MessageAttachment> files = new ArrayList<>();
                int n = 1;
                for (String b64 : imagesBase64) {
                    files.add(new BlobAttachment().setData(b64).setMimeType("image/png").setDisplayName("picture-" + n++ + ".png"));
                }
                msg.setAttachments(files);
            }
            var reply = session.sendAndWait(msg, timeout.toMillis()).get(timeout.toMillis() + 5_000, TimeUnit.MILLISECONDS);
            String text = reply == null || reply.getData() == null ? null : reply.getData().content();
            return text == null || text.isBlank() ? Optional.empty() : Optional.of(text);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        } finally {
            if (session != null) {
                try {
                    session.close();
                } catch (Exception e) {
                    // nothing to keep
                }
            }
        }
    }

    /** The JSON object in a model's answer: it may be wrapped in a code fence or in a sentence. */
    static String jsonOf(String answer) {
        String t = answer.strip();
        int open = t.indexOf('{');
        int close = t.lastIndexOf('}');
        return open >= 0 && close > open ? t.substring(open, close + 1) : t;
    }

    private static String root(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }

    /** The configured model for the step helper and failure explanations. */
    public static String textModel() {
        return ConfigManager.getInstance().get("ai.copilot.model", "gpt-4.1").strip();
    }

    /** The configured model that reads pictures. */
    public static String visionModel() {
        return ConfigManager.getInstance().get("ai.copilot.vision.model", "gpt-4.1").strip();
    }
}
