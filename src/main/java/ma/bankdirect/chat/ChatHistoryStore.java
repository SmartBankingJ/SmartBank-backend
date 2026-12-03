package ma.bankdirect.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Persists per-user chat conversations locally outside the Git repository, without storing secrets. */
public final class ChatHistoryStore {
    public record ChatMessage(
            String role,
            String text,
            String language,
            String category,
            List<RagRetriever.Reference> references,
            String timestamp
    ) {}

    public record Conversation(
            String id,
            String title,
            String createdAt,
            String updatedAt,
            List<ChatMessage> messages
    ) {}

    public record ConversationSummary(
            String id,
            String title,
            String updatedAt,
            int messageCount
    ) {}

    private final Path baseDirectory;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Map<Long, List<Conversation>> cache = new HashMap<>();

    public ChatHistoryStore() {
        this(defaultDirectory());
    }

    public ChatHistoryStore(Path baseDirectory) {
        this.baseDirectory = baseDirectory;
    }

    public static Path defaultDirectory() {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            return Path.of(localAppData, "SmartBankingJ", "chat-history");
        }
        return Path.of(System.getProperty("user.home"), ".smartbankingj", "chat-history");
    }

    public synchronized List<ConversationSummary> listSummaries(long userId) {
        List<Conversation> list = load(userId);
        List<ConversationSummary> summaries = new ArrayList<>();
        for (Conversation c : list) {
            summaries.add(new ConversationSummary(c.id(), c.title(), c.updatedAt(), c.messages().size()));
        }
        summaries.sort((a, b) -> b.updatedAt().compareTo(a.updatedAt()));
        return summaries;
    }

    public synchronized Conversation createConversation(long userId, String title) {
        List<Conversation> list = load(userId);
        String now = Instant.now().toString();
        String safeTitle = (title == null || title.isBlank()) ? "Nouvelle conversation" : title.trim();
        Conversation conv = new Conversation(UUID.randomUUID().toString(), safeTitle, now, now, new ArrayList<>());
        list.add(conv);
        saveQuietly(userId, list);
        return copyOf(conv);
    }

    public synchronized Conversation getConversation(long userId, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return null;
        for (Conversation c : load(userId)) {
            if (c.id().equals(conversationId)) {
                return copyOf(c);
            }
        }
        return null;
    }

    public synchronized Conversation appendExchange(long userId, String conversationId, ChatMessage userMsg, ChatMessage assistantMsg) {
        List<Conversation> list = load(userId);
        Conversation target = null;
        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id().equals(conversationId)) {
                target = list.get(i);
                idx = i;
                break;
            }
        }
        String now = Instant.now().toString();
        if (target == null) {
            String title = deriveTitle(userMsg.text());
            List<ChatMessage> msgs = new ArrayList<>();
            msgs.add(userMsg);
            msgs.add(assistantMsg);
            target = new Conversation(
                    conversationId == null || conversationId.isBlank() ? UUID.randomUUID().toString() : conversationId,
                    title, now, now, msgs);
            list.add(target);
        } else {
            List<ChatMessage> msgs = new ArrayList<>(target.messages());
            msgs.add(userMsg);
            msgs.add(assistantMsg);
            String title = target.messages().isEmpty() ? deriveTitle(userMsg.text()) : target.title();
            target = new Conversation(target.id(), title, target.createdAt(), now, msgs);
            list.set(idx, target);
        }
        saveQuietly(userId, list);
        return copyOf(target);
    }

    private List<Conversation> load(long userId) {
        if (cache.containsKey(userId)) {
            return cache.get(userId);
        }
        Path file = fileFor(userId);
        List<Conversation> list = new ArrayList<>();
        if (Files.exists(file)) {
            try {
                String json = Files.readString(file, StandardCharsets.UTF_8);
                Type type = new TypeToken<List<Conversation>>() {}.getType();
                List<Conversation> parsed = gson.fromJson(json, type);
                if (parsed != null) {
                    for (Conversation c : parsed) {
                        list.add(new Conversation(c.id(), c.title(), c.createdAt(), c.updatedAt(),
                                c.messages() == null ? new ArrayList<>() : new ArrayList<>(c.messages())));
                    }
                }
            } catch (Exception ignored) {
                // Corrupt file should not crash the application
            }
        }
        cache.put(userId, list);
        return list;
    }

    private void saveQuietly(long userId, List<Conversation> list) {
        try {
            Files.createDirectories(baseDirectory);
            Path file = fileFor(userId);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, gson.toJson(list), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
            // Non-blocking: UI and chat continue even if disk persistence fails
        }
    }

    private Path fileFor(long userId) {
        return baseDirectory.resolve("user-" + userId + ".json");
    }

    private static String deriveTitle(String firstMessage) {
        if (firstMessage == null || firstMessage.isBlank()) return "Conversation";
        String clean = firstMessage.trim().replaceAll("\\s+", " ");
        return clean.length() > 42 ? clean.substring(0, 42) + "…" : clean;
    }

    private static Conversation copyOf(Conversation c) {
        return new Conversation(c.id(), c.title(), c.createdAt(), c.updatedAt(), List.copyOf(c.messages()));
    }
}
