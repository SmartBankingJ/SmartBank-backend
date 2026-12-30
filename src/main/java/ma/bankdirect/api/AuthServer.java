package ma.bankdirect.api;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import ma.bankdirect.auth.*;
import ma.bankdirect.chat.*;
import ma.bankdirect.config.AppConfig;
import ma.bankdirect.db.Database;
import ma.bankdirect.dashboard.DashboardRepository;
import ma.bankdirect.exception.BusinessException;
import ma.bankdirect.exception.DataAccessException;
import ma.bankdirect.exception.InsufficientFundsException;
import ma.bankdirect.fraud.FraudDetectedException;
import ma.bankdirect.fraud.FraudDetector;
import ma.bankdirect.fraud.OnnxFraudCheck;
import ma.bankdirect.model.Transaction;
import ma.bankdirect.model.TransferReceipt;
import ma.bankdirect.model.TransferRequest;
import ma.bankdirect.security.PasswordHasher;
import ma.bankdirect.transaction.TransactionPage;
import ma.bankdirect.transaction.TransactionService;

/** Local development API. Binding is deliberately restricted to loopback (no remote HTTP passwords). */
public final class AuthServer implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService executor=Executors.newFixedThreadPool(4);
    private final AuthService service;
    private final DashboardRepository dashboard=new DashboardRepository(Database::getConnection);
    private final ChatbotService chatbot;
    private final TransactionService transactions;
    private final Gson gson=new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private final Map<String,Window> limits=new LinkedHashMap<>();
    private record Window(long minute,int count) {}
    private record PageParameters(long page,int pageSize) {}
    private record TransferReceiptResponse(String reference,BigDecimal amount,
            BigDecimal newBalance,String executedAt) {}
    private record TransactionResponse(long id,long accountId,String type,String direction,
            BigDecimal amount,BigDecimal balanceAfter,String label,
            String reference,String counterpartRib,String status,String createdAt) {}
    private record TransactionsResponse(List<TransactionResponse> transactions,long page,
            int pageSize,long totalCount) {}

    public AuthServer(AuthService service,int port) throws IOException {
        this(service, new ChatbotService(), new TransactionService(Database::getConnection), port);
    }
    public AuthServer(AuthService service,ChatbotService chatbot,int port) throws IOException {
        this(service, chatbot, new TransactionService(Database::getConnection), port);
    }
    public AuthServer(AuthService service,ChatbotService chatbot,TransactionService transactions,int port) throws IOException {
        this.service=service;
        this.chatbot=chatbot;
        this.transactions=transactions;
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",port),32);
        server.setExecutor(executor);server.createContext("/",this::handle);
    }
    public void start(){server.start();}
    public int port(){return server.getAddress().getPort();}
    @Override public void close(){server.stop(0);executor.shutdownNow();}

    private void handle(HttpExchange exchange) throws IOException {
        long started=System.nanoTime();
        try {
            String path=exchange.getRequestURI().getPath();
            String route=exchange.getRequestMethod()+" "+path;
            if("GET /health".equals(route)){reply(exchange,200,Map.of("status","up"));return;}
            if(path.equals("/auth/login") || path.equals("/auth/forgot-password") || path.equals("/auth/reset-password") || path.equals("/auth/change-password")) {
                if(!allow(exchange,path.equals("/auth/login")?30:10))throw new AuthFailure(429,"RATE_LIMITED","Trop de tentatives. Réessayez dans une minute.");
            }
            Object response;
            int responseStatus=200;
            switch(route) {
                case "POST /auth/login" -> { JsonObject b=body(exchange);response=service.login(text(b,"username"),text(b,"password")); }
                case "GET /auth/me" -> response=service.me(bearer(exchange));
                case "GET /dashboard" -> {
                    AuthIdentity identity=requireCustomer(exchange);
                    response=dashboard.load(identity.customer().id());
                }
                case "POST /transactions/transfers" -> {
                    AuthIdentity identity=requireCustomer(exchange);
                    TransferReceipt receipt=transactions.transfer(identity.customer().id(),transferRequest(body(exchange)));
                    response=new TransferReceiptResponse(receipt.reference(),receipt.amount(),receipt.newBalance(),
                            receipt.executedAt().toString());
                    responseStatus=201;
                }
                case "GET /transactions" -> {
                    AuthIdentity identity=requireCustomer(exchange);
                    PageParameters page=pagination(exchange);
                    TransactionPage result=transactions.listTransactions(identity.customer().id(),page.page(),page.pageSize());
                    List<TransactionResponse> rows=result.transactions().stream().map(this::transactionResponse).toList();
                    response=new TransactionsResponse(rows,result.page(),result.pageSize(),result.totalCount());
                }
                case "POST /auth/logout" -> {service.logout(bearer(exchange));response=Map.of("message","Déconnexion effectuée.");}
                case "POST /auth/change-password" -> {JsonObject b=body(exchange);response=service.changePassword(bearer(exchange),text(b,"currentPassword"),text(b,"newPassword"));}
                case "POST /auth/forgot-password" -> {
                    JsonObject b=body(exchange);service.requestReset(text(b,"username"));
                    response=Map.of("message","Si un compte correspond, des instructions de récupération seront transmises.","delivery",service.recoveryChannel());
                }
                case "POST /auth/reset-password" -> {
                    JsonObject b=body(exchange);service.resetPassword(text(b,"code"),text(b,"newPassword"));
                    response=Map.of("message","Mot de passe réinitialisé. Reconnectez-vous.");
                }
                case "GET /chat/conversations" -> {
                    AuthIdentity identity=service.me(bearer(exchange));
                    response=Map.of("conversations",chatbot.listConversations(identity.user().id()));
                }
                case "POST /chat/conversations" -> {
                    AuthIdentity identity=service.me(bearer(exchange));
                    JsonObject b=body(exchange);
                    String title=b.has("title") && b.get("title").isJsonPrimitive() ? b.get("title").getAsString() : null;
                    response=chatbot.createConversation(identity.user().id(), title);
                }
                case "POST /chat/message" -> {
                    AuthIdentity identity=service.me(bearer(exchange));
                    JsonObject b=body(exchange);
                    String convId=b.has("conversationId") && b.get("conversationId").isJsonPrimitive() ? b.get("conversationId").getAsString() : null;
                    response=chatbot.ask(identity.user().id(), convId, text(b,"message"));
                }
                default -> {
                    if ("GET".equals(exchange.getRequestMethod()) && path.startsWith("/chat/conversations/")) {
                        AuthIdentity identity=service.me(bearer(exchange));
                        String convId=path.substring("/chat/conversations/".length());
                        ChatHistoryStore.Conversation conv=chatbot.getConversation(identity.user().id(), convId);
                        if (conv==null) throw new AuthFailure(404,"NOT_FOUND","Conversation introuvable.");
                        response=conv;
                    } else {
                        throw new AuthFailure(404,"NOT_FOUND","Ressource introuvable.");
                    }
                }
            }
            if(path.equals("/auth/forgot-password"))minimumResetTime(started);
            reply(exchange,responseStatus,response);
        } catch(AuthFailure e) {
            if(exchange.getRequestURI().getPath().equals("/auth/forgot-password"))minimumResetTime(started);
            reply(exchange,e.status(),Map.of("code",e.code(),"message",e.getMessage()));
        } catch(FraudDetectedException e) {
            reply(exchange,409,Map.of(
                    "code","FRAUD_SUSPECTED",
                    "message","Virement bloqué : opération suspecte détectée.",
                    "probability",e.getResult().getScore()));
        } catch(InsufficientFundsException e) {
            reply(exchange,409,Map.of("code","INSUFFICIENT_FUNDS","message","Le solde est insuffisant pour effectuer ce virement."));
        } catch(BusinessException e) {
            reply(exchange,400,Map.of("code","INVALID_INPUT","message","La requête est invalide."));
        } catch(DataAccessException e) {
            System.err.println("Transaction database unavailable");
            reply(exchange,503,Map.of("code","SERVICE_UNAVAILABLE","message","Le service de transactions est indisponible. Réessayez plus tard."));
        } catch(GeminiClient.ApiException e) {
            reply(exchange,e.status(),Map.of("code",e.code(),"message",e.getMessage()));
        } catch(JsonParseException | IllegalStateException | IllegalArgumentException e) {
            reply(exchange,400,Map.of("code","INVALID_INPUT","message","La requête est invalide."));
        } catch(SQLException e) {
            System.err.println("Authentication database unavailable (SQL state: "+e.getSQLState()+", error code: "+e.getErrorCode()+", type: "+e.getClass().getSimpleName()+")");
            reply(exchange,503,Map.of("code","SERVICE_UNAVAILABLE","message","Le service de connexion est indisponible. Réessayez plus tard."));
        } catch(Exception e) {
            System.err.println("Authentication request failed: "+e.getClass().getSimpleName());
            reply(exchange,500,Map.of("code","INTERNAL_ERROR","message","Une erreur est survenue. Réessayez plus tard."));
        } finally {exchange.close();}
    }
    private AuthIdentity requireCustomer(HttpExchange e) throws SQLException {
        AuthIdentity identity=service.me(bearer(e));
        if(!"CUSTOMER".equals(identity.user().role()) || identity.customer()==null)
            throw new AuthFailure(403,"CUSTOMER_REQUIRED","Cette page est réservée aux clients.");
        return identity;
    }
    private TransferRequest transferRequest(JsonObject body) {
        Set<String> allowed=Set.of("fromAccountId","toAccountId","toRib","amount","label");
        if(!allowed.containsAll(body.keySet()))
            throw new JsonParseException("Only internal transfer fields are accepted");
        long fromAccountId=integer(body,"fromAccountId");
        boolean hasToAccountId=body.has("toAccountId") && !body.get("toAccountId").isJsonNull();
        boolean hasToRib=body.has("toRib") && !body.get("toRib").isJsonNull();
        if(hasToAccountId==hasToRib)
            throw new JsonParseException("Provide either toAccountId or toRib");
        long toAccountId;
        if(hasToRib) {
            JsonElement ribValue=body.get("toRib");
            if(!ribValue.isJsonPrimitive() || !ribValue.getAsJsonPrimitive().isString())
                throw new JsonParseException("String toRib required");
            String rib=ribValue.getAsString().trim();
            if(rib.isEmpty())throw new JsonParseException("Non-empty toRib required");
            toAccountId=transactions.accountIdByRib(rib)
                    .orElseThrow(() -> new BusinessException("Compte destinataire introuvable."));
        } else {
            toAccountId=integer(body,"toAccountId");
        }
        JsonElement amountValue=body.get("amount");
        if(amountValue==null || !amountValue.isJsonPrimitive() || !amountValue.getAsJsonPrimitive().isNumber())
            throw new JsonParseException("Numeric amount required");
        final BigDecimal amount;
        try {
            amount=amountValue.getAsBigDecimal();
        } catch(NumberFormatException e) {
            throw new JsonParseException("Numeric amount required",e);
        }
        String label=null;
        if(body.has("label") && !body.get("label").isJsonNull()) {
            JsonElement value=body.get("label");
            if(!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
                throw new JsonParseException("String label required");
            label=value.getAsString();
            if(label.length()>255)throw new JsonParseException("Label too long");
        }
        return new TransferRequest(fromAccountId,toAccountId,null,amount,label);
    }
    private long integer(JsonObject body,String name) {
        JsonElement value=body.get(name);
        if(value==null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new JsonParseException("Integral number required");
        try {
            return value.getAsBigDecimal().longValueExact();
        } catch(NumberFormatException | ArithmeticException e) {
            throw new JsonParseException("Integral number required",e);
        }
    }
    private PageParameters pagination(HttpExchange e) {
        Map<String,String> values=new HashMap<>();
        String query=e.getRequestURI().getRawQuery();
        if(query!=null && !query.isEmpty()) {
            for(String part:query.split("&",-1)) {
                if(part.isEmpty())continue;
                int separator=part.indexOf('=');
                String key=URLDecoder.decode(separator<0?part:part.substring(0,separator),StandardCharsets.UTF_8);
                String value=URLDecoder.decode(separator<0?"":part.substring(separator+1),StandardCharsets.UTF_8);
                if(("page".equals(key) || "pageSize".equals(key)) && values.putIfAbsent(key,value)!=null)
                    throw new JsonParseException("Duplicate pagination parameter");
            }
        }
        long page=queryInteger(values.getOrDefault("page","1"));
        long size=queryInteger(values.getOrDefault("pageSize","50"));
        if(page<1 || size<1 || size>100)
            throw new JsonParseException("Invalid pagination parameter");
        return new PageParameters(page,(int)size);
    }
    private long queryInteger(String value) {
        if(!value.matches("[0-9]+"))throw new JsonParseException("Positive integer required");
        try {
            return Long.parseLong(value);
        } catch(NumberFormatException e) {
            throw new JsonParseException("Positive integer required",e);
        }
    }
    private TransactionResponse transactionResponse(Transaction transaction) {
        return new TransactionResponse(transaction.getId(),transaction.getAccountId(),
                transaction.getType().name(),transaction.getDirection().name(),transaction.getAmount(),
                transaction.getBalanceAfter(),transaction.getLabel(),transaction.getReference(),
                maskRib(transaction.getCounterpartRib()),transaction.getStatus().name(),
                transaction.getCreatedAt()==null?null:transaction.getCreatedAt().toString());
    }
    private static String maskRib(String rib) {
        if(rib==null || rib.length()<8)return "RIB indisponible";
        return rib.substring(0,4)+" ... "+rib.substring(rib.length()-4);
    }
    private JsonObject body(HttpExchange e) throws IOException {
        String content=e.getRequestHeaders().getFirst("Content-Type");
        if(content==null || !content.toLowerCase(Locale.ROOT).startsWith("application/json"))
            throw new AuthFailure(415,"CONTENT_TYPE","Une requête JSON est nécessaire.");
        byte[] bytes=e.getRequestBody().readNBytes(8193);
        if(bytes.length>8192)throw new AuthFailure(413,"REQUEST_TOO_LARGE","La requête est trop volumineuse.");
        JsonElement element=gson.fromJson(new String(bytes,StandardCharsets.UTF_8),JsonElement.class);
        if(element==null || !element.isJsonObject())throw new JsonParseException("Object required");
        return element.getAsJsonObject();
    }
    private String text(JsonObject b,String name) {
        JsonElement v=b.get(name);
        if(v==null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString())throw new JsonParseException("String required");
        return v.getAsString();
    }
    private String bearer(HttpExchange e) {
        String header=e.getRequestHeaders().getFirst("Authorization");
        return header!=null && header.startsWith("Bearer ") ? header.substring(7) : null;
    }
    private synchronized boolean allow(HttpExchange e,int maximum) {
        long minute=System.currentTimeMillis()/60000;
        limits.entrySet().removeIf(entry -> entry.getValue().minute()<minute);
        String key=e.getRemoteAddress().getAddress().getHostAddress()+":"+e.getRequestURI().getPath();
        Window old=limits.get(key);
        if(old==null && limits.size()>=10000)return false;
        int count=old==null?1:old.count()+1;limits.put(key,new Window(minute,count));return count<=maximum;
    }
    private static void minimumResetTime(long start) {
        long remaining=250-(System.nanoTime()-start)/1_000_000;
        if(remaining>0)try{Thread.sleep(remaining);}catch(InterruptedException e){Thread.currentThread().interrupt();}
    }
    private void reply(HttpExchange e,int status,Object body) throws IOException {
        byte[] bytes=gson.toJson(body).getBytes(StandardCharsets.UTF_8);
        e.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        e.getResponseHeaders().set("Cache-Control","no-store");
        e.getResponseHeaders().set("X-Content-Type-Options","nosniff");
        e.sendResponseHeaders(status,bytes.length);e.getResponseBody().write(bytes);
    }
    private static void verifyDatabaseReady() {
        try (java.sql.Connection c = Database.getConnection();
             java.sql.Statement s = c.createStatement()) {
            s.executeQuery("SELECT id,username,password_hash,role,status,failed_attempts,customer_id,locked_until,must_change_password FROM users LIMIT 0").close();
            s.executeQuery("SELECT id,first_name,last_name,email,gender,birth_date,city_pop,latitude,longitude,merchant_category FROM customers LIMIT 0").close();
            s.executeQuery("SELECT token_hash FROM auth_sessions LIMIT 0").close();
            s.executeQuery("SELECT id FROM auth_events LIMIT 0").close();
            s.executeQuery("SELECT id,customer_id,balance,status FROM accounts LIMIT 0").close();
            s.executeQuery("SELECT id,account_id FROM transactions LIMIT 0").close();
            s.executeQuery("SELECT id FROM fraud_alerts LIMIT 0").close();
        } catch (SQLException e) {
            String state = e.getSQLState();
            int code = e.getErrorCode();
            System.err.println("Database preflight check failed (SQL state: " + state + ", error code: " + code + ").");
            if ("28000".equals(state) || code == 1045) {
                System.err.println("Cause: MySQL access denied for db.user='" + AppConfig.get("db.user")
                        + "'. Set SMARTBANK_DB_USER / SMARTBANK_DB_PASSWORD (or create SmartBank-backend/app.local.properties).");
            } else if ("42S02".equals(state) || "42S22".equals(state) || code == 1146 || code == 1054) {
                System.err.println("Cause: Missing table or column in database. Run: .\\scripts\\run-backend.cmd -Action migrate");
            } else if ("42000".equals(state) && code == 1049) {
                System.err.println("Cause: Unknown database. Create 'bankdirect' and run: .\\scripts\\run-backend.cmd -Action init-demo");
            } else if ("42000".equals(state) && (code == 1142 || code == 1044)) {
                System.err.println("Cause: Insufficient MySQL privileges for db.user='" + AppConfig.get("db.user")
                        + "'. Run database-admin.cmd -Action provision / grant-transactions, or use a privileged local user.");
            } else {
                System.err.println("Cause: Cannot reach or query MySQL at db.url='" + AppConfig.get("db.url") + "'. Ensure MySQL is running.");
            }
            System.exit(1);
        }
    }

    public static void main(String[] args) throws Exception {
        verifyDatabaseReady();
        RecoveryDelivery delivery=null;
        String outbox=AppConfig.get("recovery.outbox");
        String mode=AppConfig.getOrDefault("recovery.mode",outbox!=null && !outbox.isBlank()?"local":"disabled");
        if("smtp".equals(mode)) {
            delivery=ma.bankdirect.auth.SmtpRecoveryDelivery.fromConfig();
            System.out.println("Recovery delivery: SMTP (email).");
        } else if("local".equals(mode)) {
            if(outbox==null || outbox.isBlank())throw new IllegalArgumentException("SMARTBANK_RECOVERY_OUTBOX required for local recovery");
            Path directory=Path.of(outbox).toAbsolutePath();
            delivery=RecoveryDelivery.localOutbox(directory);
            System.out.println("Development recovery simulation enabled: "+directory);
        } else if(!"disabled".equals(mode))throw new IllegalArgumentException("SMARTBANK_RECOVERY_MODE must be smtp, local or disabled");
        AuthService service=new AuthService(Database::getConnection,new PasswordHasher(),Clock.systemUTC(),delivery);
        FraudDetector fraudDetector=new FraudDetector();
        TransactionService transactionService=new TransactionService(
                Database::getConnection,Clock.systemUTC(),new OnnxFraudCheck(fraudDetector));
        AuthServer api=new AuthServer(service,new ChatbotService(),transactionService,
                Integer.parseInt(AppConfig.getOrDefault("api.port","8081")));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            api.close();
            try { fraudDetector.close(); } catch (Exception ignored) {}
        }));
        api.start();
        System.out.println("SmartBanking authentication API: http://127.0.0.1:"+api.port());
    }
}
