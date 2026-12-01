package io.mangoo.core;

import com.cronutils.model.CronType;
import com.cronutils.model.definition.CronDefinitionBuilder;
import com.cronutils.parser.CronParser;
import com.google.common.reflect.TypeToken;
import com.google.inject.*;
import com.google.inject.Module;
import com.google.inject.util.Modules;
import com.mongodb.MongoCommandException;
import com.mongodb.client.model.Collation;
import com.mongodb.client.model.CollationStrength;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.ClassInfo;
import io.github.classgraph.MethodInfo;
import io.github.classgraph.ScanResult;
import io.mangoo.admin.AdminActions;
import io.mangoo.admin.AdminController;
import io.mangoo.admin.AdminStream;
import io.mangoo.admin.InstanceHeartbeat;
import io.mangoo.async.EventBus;
import io.mangoo.async.Subscriber;
import io.mangoo.cache.CacheProvider;
import io.mangoo.constants.*;
import io.mangoo.constants.Key;
import io.mangoo.crypto.PasswordHasher;
import io.mangoo.enums.Mode;
import io.mangoo.enums.Sort;
import io.mangoo.interfaces.*;
import io.mangoo.interfaces.persistence.Datastore;
import io.mangoo.persistence.MongoMessageBroker;
import io.mangoo.persistence.MongoSchema;
import io.mangoo.persistence.MongoStore;
import io.mangoo.routing.Bind;
import io.mangoo.routing.On;
import io.mangoo.routing.Router;
import io.mangoo.routing.handlers.*;
import io.mangoo.routing.routes.*;
import io.mangoo.scheduler.CronTask;
import io.mangoo.scheduler.FixedDelayTask;
import io.mangoo.scheduler.Schedule;
import io.mangoo.scheduler.Scheduler;
import io.mangoo.utils.CommonUtils;
import io.mangoo.utils.PersistenceUtils;
import io.mangoo.utils.internal.Log4jListener;
import io.mangoo.utils.internal.MangooUtils;
import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.server.HttpHandler;
import io.undertow.server.RoutingHandler;
import io.undertow.server.handlers.GracefulShutdownHandler;
import io.undertow.server.handlers.PathHandler;
import io.undertow.server.handlers.ProxyPeerAddressHandler;
import io.undertow.server.handlers.resource.ClassPathResourceManager;
import io.undertow.server.handlers.resource.ResourceHandler;
import io.undertow.server.handlers.sse.ServerSentEventConnection;
import io.undertow.server.handlers.sse.ServerSentEventConnectionCallback;
import io.undertow.util.Methods;
import io.undertow.websockets.WebSocketConnectionCallback;
import io.undertow.websockets.WebSocketProtocolHandshakeHandler;
import io.undertow.websockets.core.CloseMessage;
import io.undertow.websockets.core.WebSocketChannel;
import io.undertow.websockets.core.WebSockets;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.status.StatusLogger;
import org.apache.logging.log4j.util.Strings;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.xnio.Options;
import org.xnio.Sequence;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class Application {
    static {
        // Also set in log4j2.system.properties, so a logger created before this class still sees it
        System.setProperty("log4j2.shutdownHookEnabled", "false");
    }
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String INSTANCE_ID = instanceId(hostname());
    static {
        System.setProperty(Key.INSTANCE_ID, INSTANCE_ID);
    }
    private static final Log4jListener LOG4J_LISTENER = new Log4jListener();
    static {
        StatusLogger.getLogger().registerListener(LOG4J_LISTENER);
    }
    private static final Logger LOG = LogManager.getLogger(Application.class);
    private static final long START = System.currentTimeMillis();
    private static final Map<String, WebSocketProtocolHandshakeHandler> WEB_SOCKET_HANDLERS = new ConcurrentHashMap<>();
    private static final Map<String, io.undertow.server.handlers.sse.ServerSentEventHandler> SERVER_SENT_EVENT_HANDLERS = new ConcurrentHashMap<>();
    private static final int SECRET_BIT_LENGTH = 512;
    private static final String TLS_PROTOCOL = "TLSv1.3";
    private static final String COLLECTION = "io.mangoo.annotations.Collection";
    private static final String INDEXED = "io.mangoo.annotations.Indexed";
    private static final String SCHEDULER = "io.mangoo.annotations.Run";
    private static final String MODULE_CLASS = "app.Module";
    private static final String ALL_PACKAGES = "*";
    private static final String LOGO = """
                                                        ___     __  ___ \s
         _ __ ___    __ _  _ __    __ _   ___    ___   |_ _|   / / / _ \\\s
        | '_ ` _ \\  / _` || '_ \\  / _` | / _ \\  / _ \\   | |   / / | | | |
        | | | | | || (_| || | | || (_| || (_) || (_) |  | |  / /  | |_| |
        |_| |_| |_| \\__,_||_| |_| \\__, | \\___/  \\___/  |___|/_/    \\___/\s
                                  |___/                                 \s""";
    private static io.mangoo.core.Module module;
    private static ScheduledExecutorService scheduledExecutorService;
    private static ExecutorService executorService;
    private static String httpHost;
    private static String httpsHost;
    private static Undertow undertow;
    private static Mode mode;
    private static Injector injector;
    private static PathHandler pathHandler;
    private static GracefulShutdownHandler gracefulShutdownHandler;
    private static boolean started;
    private static volatile boolean ready;
    private static int httpPort;
    private static int httpsPort;

    private Application() {
    }

    public static void main() {
        start(Mode.PROD);
    }

    public static void start(Mode mode) {
        Objects.requireNonNull(mode, Required.MODE);

        if (!started) {
            logCheck();
            prepareMode(mode);
            userCheck();
            prepareInjector();
            applicationInitialized();
            prepareConfig();
            preparePasswordHasher();
            Thread scan = Thread.ofVirtual().start(() -> {
                try (var scanResult = scanClasspath()) {
                    prepareScheduler(scanResult);
                    prepareDatastore(scanResult);
                    prepareSubscriber(scanResult);
                } catch (Exception e) {
                    LOG.error("Failure in classpath scanning", e);
                    failsafe();
                }
            });
            prepareRoutes();
            createRoutes();
            validateUrls();
            awaitScan(scan);
            startMessageBroker();
            prepareAdmin();
            prepareUndertow();
            prepareShutdown();
            sanityChecks();
            checkDatastore();
            applicationStarted();
            showTimezone();
            showLogo();
            started = true;
            ready = true;
        }
    }

    private static void preparePasswordHasher() {
        getInstance(PasswordHasher.class);
    }

    private static void logCheck() {
        LOG4J_LISTENER.validateAndCollect();
        if (!LOG4J_LISTENER.getEvents().isEmpty()) {
            System.out.println("Log4j configuration failed with errors:"); //NOSONAR
            System.out.println("\t" + LOG4J_LISTENER.getEvents().toString()); //NOSONAR
            failsafe();
        }
    }

    // Collections, indexes, jobs and subscribers must be registered before the server accepts the first request
    private static void awaitScan(Thread scan) {
        try {
            scan.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.error("Interrupted while waiting for the classpath scan", e);
            failsafe();
        }
    }

    // Started after the classpath scan prepared its collection and before the first request may publish
    private static void startMessageBroker() {
        if (getInstance(MessageBroker.class) instanceof MongoMessageBroker broker) {
            broker.start();
        }
    }

    // Created at startup, so every instance subscribes to the admin actions and not only the one that served the dashboard
    private static void prepareAdmin() {
        if (getInstance(Config.class).isApplicationAdminEnable()) {
            getInstance(AdminActions.class);
            getInstance(InstanceHeartbeat.class).start();
            getInstance(AdminStream.class).start();
        }
    }

    static void stopHeartbeat() {
        if (getInstance(Config.class).isApplicationAdminEnable()) {
            getInstance(InstanceHeartbeat.class).stop();
        }
    }

    static void stopMessageBroker() {
        if (getInstance(MessageBroker.class) instanceof MongoMessageBroker broker) {
            broker.stop();
        }
    }

    private static void checkDatastore() {
        if (!getInstance(Datastore.class).isHealthy()) {
            LOG.error("MongoDB did not startup successfully");
            failsafe();
        }
    }

    private static void validateUrls() {
        if (!Router.validUrls()) {
            failsafe();
        }
    }

    private static void prepareScheduler(ScanResult scanResult) {
        var config = getInstance(Config.class);

        if (config.isSchedulerEnabled()) {
            scheduledExecutorService = Executors.newSingleThreadScheduledExecutor();
            executorService = Executors.newThreadPerTaskExecutor(Thread.ofPlatform().factory());

            // Only @Run is evaluated, other methods and annotations of a job class are irrelevant
            scanResult.getClassesWithMethodAnnotation(SCHEDULER).forEach(classInfo ->
                classInfo.getMethodInfo().stream()
                    .filter(methodInfo -> methodInfo.hasAnnotation(SCHEDULER))
                    .forEach(methodInfo -> {
                        String at = ((String) methodInfo.getAllAnnotationInfo(SCHEDULER)
                                .getParameterValues().getValue("at"))
                                .toLowerCase(Locale.ENGLISH)
                                .trim();

                        if (at.contains("every")) {
                            at = at.replace("every", Strings.EMPTY).trim();
                            var timespan = at.substring(0, at.length() - 1);
                            var duration = at.substring(at.length() - 1);
                            schedule(classInfo, methodInfo, false, getSeconds(timespan, duration), at);
                        } else if (StringUtils.isNotBlank(at)) {
                            schedule(classInfo, methodInfo, true, 0, at);
                        }
                    })
            );
        }
    }

    private static long getSeconds(String timespan, String duration) {
        Objects.requireNonNull(timespan, "timespan can not be null");
        Objects.requireNonNull(duration, "duration can not be null");

        var time = Long.parseLong(timespan);
        return switch(duration) {
            case "m" -> time * 60;
            case "h" -> time * 3600;
            case "d" -> time * 86400;
            default  -> time;
        };
    }

    private static void schedule(ClassInfo classInfo, MethodInfo methodInfo, boolean isCron, long time, String at) {
        Objects.requireNonNull(classInfo, "classInfo can not be null");
        Objects.requireNonNull(methodInfo, "methodInfo can not be null");
        Objects.requireNonNull(at, "at can not be null");

        Class<?> clazz = null;
        try {
            clazz = loadClass(classInfo);
            getInstance(clazz);
        } catch (Exception e) {
            LOG.error("Failed to scheduled a task as class creation ran into an error. Check class '{}' with method '{}'", classInfo.getName(), methodInfo.getName(), e);
            failsafe();
        }

        if (!isSchedulable(clazz, methodInfo.getName())) {
            LOG.error("@Run method '{}' in class '{}' must be public and without parameters", methodInfo.getName(), classInfo.getName());
            failsafe();
        }

        if (isCron) {
            try {
                var parser = new CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX));
                var quartzCron = parser.parse(at);
                quartzCron.validate();

                var cronTask = new CronTask(clazz, methodInfo.getName(), at);
                ScheduledFuture<?> scheduledFuture = cronTask.schedule();
                if (scheduledFuture == null) {
                    throw new IllegalArgumentException("Cron '" + at + "' has no further execution");
                }
                getInstance(Scheduler.class).addSchedule(Schedule.of(clazz.toString(), methodInfo.getName(), at, cronTask::getScheduledFuture, true));

                LOG.info("Successfully scheduled cron task from class '{}' with method '{}' and cron '{}'", classInfo.getName(), methodInfo.getName(), at);
            } catch (IllegalArgumentException e) {
                LOG.error("Scheduled cron task found, but the unix cron is invalid", e);
                failsafe();
            }
        } else {
            if (time > 0) {
                var fixedDelayTask = new FixedDelayTask(clazz, methodInfo.getName(), time);
                fixedDelayTask.schedule();
                getInstance(Scheduler.class).addSchedule(Schedule.of(clazz.toString(), methodInfo.getName(), "every " + at, fixedDelayTask::getScheduledFuture, false));

                LOG.info("Successfully scheduled task from class '{}' with method '{}' at rate 'Every {}'", classInfo.getName(), methodInfo.getName(), at);
            } else {
                LOG.error("Scheduled task found, but unable to schedule it. Check class '{}' with method '{}' at rate 'Every {}'", classInfo.getName(), methodInfo.getName(), at);
                failsafe();
            }
        }
    }

    record IndexDefinition(String field, Bson keys, IndexOptions options) { }

    // One index per @Indexed field; other annotations on the field and their order are irrelevant.
    static List<IndexDefinition> getIndexDefinitions(Class<?> clazz) {
        Objects.requireNonNull(clazz, Required.CLASS);

        List<IndexDefinition> indexes = new ArrayList<>();
        for (var field : clazz.getDeclaredFields()) {
            var indexed = field.getAnnotation(io.mangoo.annotations.Indexed.class);
            if (indexed == null) {
                continue;
            }

            var options = new IndexOptions().unique(indexed.unique());
            if (!indexed.caseSensitive()) {
                options.collation(Collation.builder()
                        .locale("en")
                        .collationStrength(CollationStrength.SECONDARY)
                        .build());
            }

            Bson keys = indexed.sort() == Sort.ASCENDING
                    ? Indexes.ascending(field.getName())
                    : Indexes.descending(field.getName());

            indexes.add(new IndexDefinition(field.getName(), keys, options));
        }

        return indexes;
    }

    private static void prepareDatastore(ScanResult scanResult) {
        var config = getInstance(Config.class);
        if (config.isPersistenceEnabled()) {
            scanResult.getClassesWithAnnotation(COLLECTION).forEach(classInfo -> {
                var collection = loadClass(classInfo).getAnnotation(io.mangoo.annotations.Collection.class);
                PersistenceUtils.addCollection(classInfo.getName(), collection.name());
            });

            Datastore datastore = getInstance(Datastore.class);
            checkMongoVersion(datastore);

            String schema = config.getMongoSchema();
            if (!MongoSchema.CREATE.equals(schema) && !MongoSchema.VALIDATE.equals(schema)) {
                throw new IllegalArgumentException(Key.PERSISTENCE_MONGO_SCHEMA + " must be " + MongoSchema.CREATE + " or " + MongoSchema.VALIDATE + ", but is " + schema);
            }

            List<Class<?>> indexed = scanResult.getClassesWithFieldAnnotation(INDEXED).stream()
                    .<Class<?>>map(Application::loadClass)
                    .toList();
            List<MongoStore> stores = Stream.of(AttemptStore.class, OneTimeStore.class, TokenBlacklist.class, MessageBroker.class, InstanceRegistry.class)
                    .map(Application::getInstance)
                    .filter(MongoStore.class::isInstance)
                    .map(MongoStore.class::cast)
                    .toList();

            if (MongoSchema.CREATE.equals(schema)) {
                createSchema(datastore, indexed, stores);
            } else {
                validateSchema(datastore, indexed, stores);
            }
        }
    }

    private static void createSchema(Datastore datastore, List<Class<?>> indexed, List<MongoStore> stores) {
        for (Class<?> clazz : indexed) {
            for (IndexDefinition index : getIndexDefinitions(clazz)) {
                try {
                    datastore.addIndex(clazz, index.keys(), index.options());
                } catch (MongoCommandException e) {
                    LOG.error("Failed to add mongodb index for class {} and index name {}", clazz, index.field(), e);
                    throw e;
                }
            }
        }

        stores.forEach(MongoStore::prepare);
    }

    // Creates nothing, so a database user without the right to create collections and indexes can run the application
    static void validateSchema(Datastore datastore, List<Class<?>> indexed, List<MongoStore> stores) {
        List<String> missing = new ArrayList<>();
        for (Class<?> clazz : indexed) {
            String name = PersistenceUtils.getCollectionName(clazz);
            if (name == null) {
                continue;
            }

            var collection = datastore.getMongoDatabase().getCollection(name);
            for (IndexDefinition index : getIndexDefinitions(clazz)) {
                if (!MongoSchema.hasIndex(collection, index.keys(), index.options())) {
                    missing.add(MongoSchema.createIndexCommand(name, index.keys(), index.options()));
                }
            }
        }
        stores.forEach(store -> missing.addAll(store.validate()));

        if (!missing.isEmpty()) {
            throw new IllegalStateException(Key.PERSISTENCE_MONGO_SCHEMA + " is " + MongoSchema.VALIDATE
                    + ", but the database lacks the following, create it with mongosh:\n  " + String.join("\n  ", missing));
        }
    }

    // Pipeline updates and $$NOW of the shared stores require MongoDB 4.2
    private static void checkMongoVersion(Datastore datastore) {
        var buildInfo = datastore.getMongoDatabase().runCommand(new Document("buildInfo", 1));
        List<Integer> version = buildInfo.getList("versionArray", Integer.class);
        if (!isSupportedMongoVersion(version)) {
            throw new IllegalStateException("MongoDB " + buildInfo.getString("version") + " is not supported, mangoo I/O requires MongoDB 4.2 or later");
        }
    }

    static boolean isSupportedMongoVersion(List<Integer> version) {
        if (version == null || version.size() < 2) {
            return false;
        }

        return version.get(0) > 4 || (version.get(0) == 4 && version.get(1) >= 2);
    }

    @SuppressWarnings("unchecked")
    private static void prepareSubscriber(ScanResult scanResult) {
        scanResult.getAllClassesImplementing(Subscriber.class).forEach(classInfo -> {
            if (classInfo.isAbstract() || classInfo.isInterface()) {
                return;
            }

            var subscriberClass = loadClass(classInfo);
            Class<?> eventType = TypeToken.of(subscriberClass)
                    .resolveType(Subscriber.class.getTypeParameters()[0])
                    .getRawType();

            if (eventType == Object.class) {
                LOG.warn("Could not determine the event type of subscriber '{}', declare it as Subscriber<EventType>", subscriberClass);
            } else {
                getInstance(EventBus.class).register(eventType.getName(), subscriberClass);
                LOG.info("Registered subscriber '{}' for '{}'", subscriberClass, eventType.getName());
            }
        });
    }

    private static void userCheck() {
        String osName = System.getProperty("os.name");
        if (StringUtils.isNotBlank(osName) && !osName.startsWith("Windows")) {
            String [] command = {"id", "-u"};

            try {
                Process exec = Runtime.getRuntime().exec(command); //NOSONAR
                var input = new BufferedReader(new InputStreamReader(exec.getInputStream(), StandardCharsets.UTF_8));
                String output = input.lines().collect(Collectors.joining(System.lineSeparator()));

                input.close();

                if (isRootForbidden(output, mode)) {
                    LOG.error("Can not run application as root in PROD mode, run it as an unprivileged user (e.g. USER in the Docker image)");
                    failsafe();
                }
            } catch (IOException e) {
                LOG.error("Failed to check if application is started as root", e);
            }
        }
    }

    public static boolean inDevMode() {
        return Mode.DEV == mode;
    }

    // Task invokes the method via getMethod, which only finds public methods without parameters
    static boolean isSchedulable(Class<?> clazz, String methodName) {
        try {
            clazz.getMethod(methodName);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    static boolean isEmbeddedInProd(Mode mode, boolean persistence, Boolean embedded) {
        return mode == Mode.PROD && persistence && Boolean.TRUE.equals(embedded);
    }

    static boolean isRootForbidden(String uid, Mode mode) {
        return mode == Mode.PROD && "0".equals(StringUtils.trim(uid));
    }

    public static boolean inProdMode() {
        return Mode.PROD == mode;
    }

    public static boolean inTestMode() {
        return Mode.TEST == mode;
    }

    public static Mode getMode() {
        return mode;
    }

    public static ScheduledExecutorService getScheduledExecutorService() {
        return scheduledExecutorService;
    }

    public static ExecutorService getExecutorService() {
        return executorService;
    }

    public static Injector getInjector() {
        return injector;
    }

    public static boolean isStarted() {
        return started;
    }

    public static LocalDateTime getStart() {
        var config = getInstance(Config.class);

        return LocalDateTime.ofInstant(
                Instant.ofEpochMilli(START),
                config.getApplicationTimeZoneId()
        );
    }

    public static Duration getUptime() {
        return Duration.between(getStart(), LocalDateTime.now());
    }

    public static <T> T getInstance(Class<T> clazz) {
        Objects.requireNonNull(clazz, Required.CLASS);

        return injector.getInstance(clazz);
    }

    public static void stopUndertow() {
        if (undertow != null) {
            undertow.stop();
        }
    }

    private static void prepareMode(Mode providedMode) {
        final String applicationMode = System.getProperty(Key.APPLICATION_MODE);
        if (StringUtils.isNotBlank(applicationMode)) {
            mode = switch (applicationMode.toLowerCase(Locale.ENGLISH)) {
                case "dev"  -> Mode.DEV;
                case "test" -> Mode.TEST;
                default     -> Mode.PROD;
            };
        } else {
            mode = providedMode;
        }
    }

    private static void prepareInjector() {
        injector = Guice.createInjector(Stage.PRODUCTION, getModules());
    }

    private static void applicationInitialized() {
        getInstance(MangooBootstrap.class).applicationInitialized();
    }

    private static void prepareConfig() {
        var config = getInstance(Config.class);

        config.validate();
        if (!config.isValid()) {
            LOG.error("Application configuration is invalid");
            failsafe();
        }

        // The cookie secrets and keys fall back to it, and the admin and hashing code use it directly
        if (StringUtils.isBlank(config.getApplicationSecret())) {
            LOG.error("{} is required, also if every cookie has dedicated secrets and keys", Key.APPLICATION_SECRET);
            failsafe();
            return;
        }

        checkSecret(Key.APPLICATION_SECRET, config.getApplicationSecret().getBytes(StandardCharsets.UTF_8));
        checkSecret(Key.AUTHENTICATION_COOKIE_SECRET, config.getAuthenticationCookieSecret());
        checkSecret(Key.SESSION_COOKIE_SECRET, config.getSessionCookieSecret());
        checkSecret(Key.FLASH_COOKIE_SECRET, config.getFlashCookieSecret());
        checkKey(Key.AUTHENTICATION_COOKIE_KEY, config.getAuthenticationCookieKey());
        checkKey(Key.SESSION_COOKIE_KEY, config.getSessionCookieKey());
        checkKey(Key.FLASH_COOKIE_KEY, config.getFlashCookieKey());

        if (StringUtils.isNotBlank(config.getString(Key.APPLICATION_API_KEY))) {
            checkKey(Key.APPLICATION_API_KEY, config.getString(Key.APPLICATION_API_KEY).getBytes(StandardCharsets.UTF_8));
        }

        if (config.getAllConfigurations().containsKey(Key.APPLICATION_ALLOWED_ORIGINS) && StringUtils.isBlank(config.getString(Key.APPLICATION_ALLOWED_ORIGINS))) {
            LOG.error("application.allowedOrigins is present in config.yaml, but has no value.");
            failsafe();
        }

        if (config.getAllConfigurations().containsKey(Key.APPLICATION_ADMIN_SECRET) && StringUtils.isBlank(config.getString(Key.APPLICATION_ADMIN_SECRET))) {
            LOG.error("application.admin.secret is present in config.yaml, but has no value.");
            failsafe();
        }

        if (!("Strict").equals(config.getSessionCookieSameSiteMode()) && !("Lax").equals(config.getSessionCookieSameSiteMode())) {
            LOG.error("Only 'Strict' or 'Lax' is allowed in session.cookie.samesitemode is allowed");
            failsafe();
        }

        if (!("Strict").equals(config.getAuthenticationCookieSameSiteMode()) && !("Lax").equals(config.getAuthenticationCookieSameSiteMode())) {
            LOG.error("Only 'Strict' or 'Lax' is allowed in authentication.cookie.samesitemode is allowed");
            failsafe();
        }
    }

    private static void sanityChecks() {
        var config = getInstance(Config.class);
        List<String> warnings = new ArrayList<>();

        if (!config.isAuthenticationCookieSecure()) {
            var warning = "Authentication cookie has secure flag set to 'false'. It is highly recommended to set authentication.cookie.secure to 'true' in an production environment.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Default.AUTHENTICATION_COOKIE_NAME.equals(config.getAuthenticationCookieName())) {
            var warning = "Authentication cookie name has default value. Consider changing authentication.cookie.name to an application specific value.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (!config.isSessionCookieSecure()) {
            var warning = "Session cookie has secure flag set to 'false'. It is highly recommended to set session.cookie.secure to 'true' in an production environment.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Default.SESSION_COOKIE_NAME.equals(config.getSessionCookieName())) {
            var warning = "Session cookie name has default value. Consider changing session.cookie.name to an application specific value.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Default.FLASH_COOKIE_NAME.equals(config.getFlashCookieName())) {
            var warning = "Flash cookie name has default value. Consider changing flash.cookie.name to an application specific value.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Arrays.equals(config.getAuthenticationCookieSecret(), config.getApplicationSecret().getBytes(StandardCharsets.UTF_8))) {
            var warning = "Authentication cookie secret is using application secret. It is highly recommended to set a dedicated value to authentication.cookie.secret.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Arrays.equals(config.getSessionCookieSecret(), config.getApplicationSecret().getBytes(StandardCharsets.UTF_8))) {
            var warning = "Session cookie secret is using application secret. It is highly recommended to set a dedicated value to session.cookie.secret.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Arrays.equals(config.getFlashCookieSecret(), config.getApplicationSecret().getBytes(StandardCharsets.UTF_8))) {
            var warning = "Flash cookie secret is using application secret. It is highly recommended to set a dedicated value to flash.cookie.secret.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Arrays.equals(config.getAuthenticationCookieKey(), config.getApplicationSecret().getBytes(StandardCharsets.UTF_8))) {
            var warning = "Authentication cookie key is using application secret. It is highly recommended to set a dedicated value to authentication.cookie.key.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Arrays.equals(config.getSessionCookieKey(), config.getApplicationSecret().getBytes(StandardCharsets.UTF_8))) {
            var warning = "Session cookie key is using application secret. It is highly recommended to set a dedicated value to session.cookie.key.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (Arrays.equals(config.getFlashCookieKey(), config.getApplicationSecret().getBytes(StandardCharsets.UTF_8))) {
            var warning = "Flash cookie key is using application secret. It is highly recommended to set a dedicated value to flash.cookie.key.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        if (isEmbeddedInProd(mode, config.isPersistenceEnabled(), config.isMongoEmbedded(Default.PERSISTENCE_PREFIX))) {
            var warning = "Embedded MongoDB is enabled in prod mode. Every instance starts its own database and shares no state with other instances. It is highly recommended to use an external MongoDB in a production environment.";
            warnings.add(warning);
            LOG.warn(warning);
        }

        getInstance(CacheProvider.class)
                .getCache(CacheName.APPLICATION)
                .put(Key.MANGOOIO_WARNINGS, warnings);
    }

    private static void prepareRoutes() {
        getInstance(MangooBootstrap.class).initializeRoutes();

        Router.getRequestRoutes().forEach((RequestRoute requestRoute) -> {
            if (!methodExists(requestRoute.getControllerMethod(), requestRoute.getControllerClass())) {
                LOG.error("Could not find controller method '{}' in controller class '{}'", requestRoute.getControllerMethod(), requestRoute.getControllerClass());
                failsafe();
            }
        });
    }

    private static boolean methodExists(String controllerMethod, Class<?> controllerClass) {
        Objects.requireNonNull(controllerMethod, Required.CONTROLLER_METHOD);
        Objects.requireNonNull(controllerClass, Required.CONTROLLER_CLASS);

        return Arrays.stream(controllerClass.getMethods()).anyMatch(method -> method.getName().equals(controllerMethod));
    }

    private static void createRoutes() {
        pathHandler = new PathHandler(getRoutingHandler());

        Router.getServerSentEventRoutes().forEach((ServerSentEventRoute serverSentEventRoute) -> {
                    Class<? extends ServerSentEventConnectionCallback> clazz = serverSentEventRoute.getHandler();
                    ServerSentEventConnectionCallback callback = clazz == null
                            ? getInstance(ServerSentEventHandler.class)
                            : getInstance(clazz);

                    var serverSentEventHandler = ServerSentEventHandler.serverSentEvents(callback);
                    SERVER_SENT_EVENT_HANDLERS.put(serverSentEventRoute.getUrl(), serverSentEventHandler);
                    pathHandler.addExactPath(serverSentEventRoute.getUrl(), ServerSentEventHandler.withHeaders(serverSentEventHandler));
                }
        );

        Router.getWebSocketRoutes().forEach((WebSocketRoute webSocketRoute) -> {
                    Class<? extends WebSocketConnectionCallback> clazz = webSocketRoute.getHandler();
                    WebSocketProtocolHandshakeHandler webSocketHandler = Handlers.websocket(getInstance(clazz));
                    WEB_SOCKET_HANDLERS.put(webSocketRoute.getUrl(), webSocketHandler);
                    pathHandler.addExactPath(webSocketRoute.getUrl(), webSocketHandler);
                }
        );

        Router.getPathRoutes().forEach((PathRoute pathRoute) ->
                pathHandler.addPrefixPath(pathRoute.getUrl(),
                        new ResourceHandler(new ClassPathResourceManager(Thread.currentThread().getContextClassLoader(), Default.FILES_FOLDER + pathRoute.getUrl())))
        );

        if (getInstance(Config.class).isApplicationAdminEnable()) {
            pathHandler.addExactPath("/@admin/stream", getInstance(AdminStream.class).handler());
        }

        pathHandler.addPrefixPath("/@admin/assets/",
                new ResourceHandler(new ClassPathResourceManager(Thread.currentThread().getContextClassLoader(), "templates/@admin/assets/")));
    }

    private static RoutingHandler getRoutingHandler() {
        // Do not rewrite route template values into query parameters, otherwise a client query parameter could override a route parameter.
        var routingHandler = Handlers.routing(false);
        routingHandler.setFallbackHandler(getInstance(FallbackHandler.class));

        var config = getInstance(Config.class);
        if (config.isApplicationAdminEnable()) {
            Bind.controller(AdminController.class)
                    .withRoutes(
                            On.get().to("/@admin").respondeWith("index"),
                            On.get().to("/@admin/cache").respondeWith("cache"),
                            On.get().to("/@admin/login").respondeWith("login"),
                            On.get().to("/@admin/twofactor").respondeWith("twofactor"),
                            On.get().to("/@admin/scheduler").respondeWith("scheduler"),
                            On.get().to("/@admin/routes").respondeWith("routes"),
                            On.get().to("/@admin/security").respondeWith("security"),
                            On.get().to("/@admin/smtp").respondeWith("smtp"),
                            On.get().to("/@admin/logout").respondeWith("logout"),
                            On.post().to("/@admin/authenticate").respondeWith("authenticate"),
                            On.post().to("/@admin/verify").respondeWith("verify"),
                            On.post().to("/@admin/cache/clear").respondeWith("clearCache"),
                            On.post().to("/@admin/metrics/reset").respondeWith("resetMetrics"),
                            On.post().to("/@admin/smtp/test").respondeWith("sendTestMail").withBlocking()
                    );
        }

        Router.getRequestRoutes().forEach((RequestRoute requestRoute) -> {
            var dispatcherHandler = new DispatcherHandler(
                    requestRoute.getControllerClass(),
                    requestRoute.getControllerMethod(),
                    requestRoute.isBlocking(),
                    requestRoute.hasAuthentication()
            );

            routingHandler.add(requestRoute.getMethod().toString(), requestRoute.getUrl(), dispatcherHandler);
        });

        var resourceHandler = Handlers.resource(new ClassPathResourceManager(
                Thread.currentThread().getContextClassLoader(),
                Default.FILES_FOLDER + '/'));

        Router.getFileRoutes().forEach((FileRoute fileRoute) -> routingHandler.add(Methods.GET, fileRoute.getUrl(), resourceHandler));

        return routingHandler;
    }

    private static void prepareUndertow() {
        var config = getInstance(Config.class);

        HttpHandler httpHandler;
        if (config.isMetricsEnable()) {
            httpHandler = MetricsHandler.HANDLER_WRAPPER.wrap(ExceptionHandler.wrap(pathHandler));
        } else {
            httpHandler = ExceptionHandler.wrap(pathHandler);
        }

        if (config.isOtlpEnable()) {
            httpHandler = new TelemetryHandler(httpHandler);
        }

        gracefulShutdownHandler = new GracefulShutdownHandler(proxy(httpHandler, config.isConnectorProxy()));

        var builder = Undertow.builder()
                .setServerOption(UndertowOptions.MAX_ENTITY_SIZE, config.getUndertowMaxEntitySize())
                .setServerOption(UndertowOptions.MAX_PARAMETERS, Default.UNDERTOW_MAX_PARAMETERS)
                .setServerOption(UndertowOptions.MAX_HEADER_SIZE, Default.UNDERTOW_MAX_HEADER_SIZE)
                .setHandler(new HealthHandler(gracefulShutdownHandler, Application::isReady));

        httpHost = config.getConnectorHttpHost();
        httpPort = config.getConnectorHttpPort();
        httpsHost = config.getConnectorHttpsHost();
        httpsPort = config.getConnectorHttpsPort();

        var hasConnector = false;
        if (httpPort > 0 && StringUtils.isNotBlank(httpHost)) {
            builder.addHttpListener(httpPort, httpHost);
            hasConnector = true;
        }

        if (httpsPort > 0 && StringUtils.isNotBlank(httpsHost)) {
            if (StringUtils.isBlank(config.getConnectorHttpsKeystore())) {
                LOG.error("The HTTPS connector requires a PKCS12 file with key and certificate in {}", Key.CONNECTOR_HTTPS_KEYSTORE);
                failsafe();
            }

            try {
                addHttpsListener(builder, httpsPort, httpsHost, sslContext(
                        Path.of(config.getConnectorHttpsKeystore()),
                        StringUtils.defaultString(config.getConnectorHttpsPassword()).toCharArray(),
                        config.getConnectorHttpsCertificateAlias()));
                hasConnector = true;
            } catch (IllegalStateException e) {
                LOG.error("Failed to create the HTTPS connector", e);
                failsafe();
            }
        }

        if (hasConnector) {
            undertow = builder.build();
            undertow.start();
        } else {
            LOG.error("No connector found! Please configure a HTTP and/or an HTTPS connector in your config.yaml file");
            failsafe();
        }
    }

    private static void showTimezone() {
        LOG.info("Using timezone: {}", TimeZone.getDefault().getID());
    }

    @SuppressFBWarnings(justification = "Buffer only used locally, without user input", value = "CRLF_INJECTION_LOGS")
    private static void showLogo() {
        var logo = '\n' +
                LOGO +
                "\n\nhttps://github.com/svenkubiak/mangooio | " +
                MangooUtils.getVersion() +
                '\n';

        LOG.info(logo);

        if (httpPort > 0 && StringUtils.isNotBlank(httpHost)) {
            LOG.info("HTTP connector listening @{}:{}", httpHost, httpPort);
        }

        if (httpsPort > 0 && StringUtils.isNotBlank(httpsHost)) {
            LOG.info("HTTPS connector listening @{}:{}", httpsHost, httpsPort);
        }

        LOG.info("mangoo I/O application started in {} ms in {} mode as instance '{}'. Enjoy.", System.currentTimeMillis() - START, mode, INSTANCE_ID);
    }

    // Secrets are used as dir/A256CBC_HS512 key, which requires exactly 512 bit; any other length fails at runtime.
    private static void checkSecret(String property, byte[] secret) {
        if (!isValidSecret(secret)) {
            LOG.error("{} must be exactly 512 bit (64 bytes) as it is used as AES-256/HMAC-512 encryption key, but has {} bits.", property, CommonUtils.bitLength(secret));
            failsafe();
        }
    }

    private static void checkKey(String property, byte[] key) {
        if (!isValidKey(key)) {
            LOG.error("{} must be at least 512 bit (64 bytes) as it is used as HMAC-512 signing key, but has only {} bits.", property, CommonUtils.bitLength(key));
            failsafe();
        }
    }

    static boolean isValidSecret(byte[] secret) {
        return secret != null && CommonUtils.bitLength(secret) == SECRET_BIT_LENGTH;
    }

    static boolean isValidKey(byte[] key) {
        return key != null && CommonUtils.bitLength(key) >= SECRET_BIT_LENGTH;
    }

    private static List<Module> getModules() {
        final List<Module> modules = new ArrayList<>();
        try {
            module = new io.mangoo.core.Module();
            modules.add(override(module, (AbstractModule) Class.forName(MODULE_CLASS).getConstructor().newInstance()));
        } catch (InstantiationException | IllegalAccessException | IllegalArgumentException | InvocationTargetException
                 | NoSuchMethodException | SecurityException | ClassNotFoundException e) {
            LOG.error("Failed to load modules. Check that app/Module.java exists in your application", e);
            failsafe();
        }

        return modules;
    }

    // SSLContext.getInstance("TLSv1.3") still enables TLS 1.2 on the server side, so the protocols are restricted explicitly.
    // HTTP/2 is enabled on this listener only. A plain HTTP listener on the same builder stays HTTP/1.1.
    static Undertow.Builder addHttpsListener(Undertow.Builder builder, int port, String host, SSLContext sslContext) {
        return builder
                .setSocketOption(Options.SSL_ENABLED_PROTOCOLS, Sequence.of(TLS_PROTOCOL))
                .addListener(new Undertow.ListenerBuilder()
                        .setType(Undertow.ListenerType.HTTPS)
                        .setHost(host)
                        .setPort(port)
                        .setSslContext(sslContext)
                        .setHttp2Enabled(true));
    }

    static SSLContext sslContext(Path keystore, char[] password, String alias) {
        Objects.requireNonNull(keystore, "keystore can not be null");
        Objects.requireNonNull(password, Required.PASSWORD);

        try (var inputStream = Files.newInputStream(keystore)) {
            var keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(inputStream, password);

            String keyAlias = StringUtils.isNotBlank(alias) ? alias : singleKeyAlias(keyStore, keystore);
            if (!keyStore.isKeyEntry(keyAlias) || keyStore.getCertificateChain(keyAlias) == null) {
                throw new IllegalStateException(keystore + " has no key entry with a certificate under the alias '" + keyAlias + "'");
            }

            // Only the selected entry is handed to the key manager, so other entries of the file can not be picked
            var selected = KeyStore.getInstance("PKCS12");
            selected.load(null, null);
            selected.setKeyEntry(keyAlias, keyStore.getKey(keyAlias, password), password, keyStore.getCertificateChain(keyAlias));

            var keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagerFactory.init(selected, password);

            var sslContext = SSLContext.getInstance(TLS_PROTOCOL);
            sslContext.init(keyManagerFactory.getKeyManagers(), null, SECURE_RANDOM);

            return sslContext;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("Failed to load the HTTPS keystore " + keystore, e);
        }
    }

    private static String singleKeyAlias(KeyStore keyStore, Path keystore) throws KeyStoreException {
        List<String> aliases = new ArrayList<>();
        for (String alias : Collections.list(keyStore.aliases())) {
            if (keyStore.isKeyEntry(alias)) {
                aliases.add(alias);
            }
        }

        if (aliases.size() != 1) {
            throw new IllegalStateException(keystore + " holds " + aliases.size() + " key entries, set " + Key.CONNECTOR_HTTPS_CERTIFICATE_ALIAS);
        }

        return aliases.getFirst();
    }

    // A binding of the application replaces the core binding of the same key instead of failing as a duplicate
    static Module override(Module core, Module application) {
        Objects.requireNonNull(core, "core module can not be null");
        Objects.requireNonNull(application, "application module can not be null");

        return Modules.override(core).with(application);
    }

    static HttpHandler proxy(HttpHandler next, boolean enabled) {
        return enabled ? new ProxyPeerAddressHandler(next) : next;
    }

    static String instanceId(String hostname) {
        var bytes = new byte[3];
        SECURE_RANDOM.nextBytes(bytes);

        return StringUtils.defaultIfBlank(StringUtils.trim(hostname), "mangooio") + "-" + HexFormat.of().formatHex(bytes);
    }

    // HOSTNAME is set in containers. Otherwise the JVM name is pid@hostname from gethostname.
    // InetAddress.getLocalHost() would resolve that name through DNS and can hang while the class initializes.
    private static String hostname() {
        var hostname = System.getenv("HOSTNAME");
        if (StringUtils.isNotBlank(hostname)) {
            return hostname;
        }

        return hostnameFromRuntimeName(ManagementFactory.getRuntimeMXBean().getName());
    }

    static String hostnameFromRuntimeName(String runtimeName) {
        if (runtimeName == null) {
            return null;
        }

        int separator = runtimeName.indexOf('@');
        if (separator < 0 || separator == runtimeName.length() - 1) {
            return null;
        }

        return runtimeName.substring(separator + 1);
    }

    public static String getInstanceId() {
        return INSTANCE_ID;
    }

    public static boolean isReady() {
        return ready;
    }

    static void markShuttingDown() {
        ready = false;
    }

    /** Open server-sent event connections of this instance by route URL. */
    public static Map<String, Integer> getServerSentEventConnections() {
        Map<String, Integer> connections = new TreeMap<>();
        SERVER_SENT_EVENT_HANDLERS.forEach((url, handler) -> connections.put(url, handler.getConnections().size()));

        return connections;
    }

    /** Open WebSocket connections of this instance by route URL. */
    public static Map<String, Integer> getWebSocketConnections() {
        Map<String, Integer> connections = new TreeMap<>();
        WEB_SOCKET_HANDLERS.forEach((url, handler) -> connections.put(url, handler.getPeerConnections().size()));

        return connections;
    }

    static void closeServerSentEvents() {
        closeServerSentEvents(List.copyOf(SERVER_SENT_EVENT_HANDLERS.values()));
        if (getInstance(Config.class).isApplicationAdminEnable()) {
            getInstance(AdminStream.class).stop();
        }
    }

    static void closeServerSentEvents(List<io.undertow.server.handlers.sse.ServerSentEventHandler> handlers) {
        for (io.undertow.server.handlers.sse.ServerSentEventHandler handler : handlers) {
            handler.getConnections().forEach(ServerSentEventConnection::shutdown);
        }
    }

    static void closeWebSockets() {
        closeWebSockets(List.copyOf(WEB_SOCKET_HANDLERS.values()));
    }

    static void closeWebSockets(List<WebSocketProtocolHandshakeHandler> handlers) {
        for (WebSocketProtocolHandshakeHandler handler : handlers) {
            for (WebSocketChannel channel : handler.getPeerConnections()) {
                WebSockets.sendClose(CloseMessage.GOING_AWAY, "Server shutdown", channel, null);
            }
        }
    }

    static boolean drain(long timeoutMillis) throws InterruptedException {
        if (gracefulShutdownHandler == null) {
            return true;
        }

        gracefulShutdownHandler.shutdown();
        return gracefulShutdownHandler.awaitShutdown(Math.max(0, timeoutMillis));
    }

    private static void applicationStarted() {
        getInstance(MangooBootstrap.class).applicationStarted();
    }

    private static void failsafe() {
        System.out.print("Failed to start mangoo I/O application"); //NOSONAR Intentionally as we want to exit the application at this point
        System.exit(1); //NOSONAR Intentionally as we want to exit the application at this point
    }

    private static void prepareShutdown() {
        Runtime
                .getRuntime()
                .addShutdownHook(getInstance(Shutdown.class));
    }

    static ScanResult scanClasspath() {
        long start = System.currentTimeMillis();
        var scanResult = new ClassGraph()
                .enableClasspath()
                .enableNonSystemModules()
                .enableClassInfo()
                .enableMethodInfo()
                .enableFieldInfo()
                .enableAnnotationInfo()
                .ignoreClassVisibility()
                .ignoreMethodVisibility()
                .ignoreFieldVisibility()
                .acceptPackages(ALL_PACKAGES)
                .rejectPackages(Const.SCAN_REJECTED_PACKAGES.toArray(String[]::new))
                .scan();

        LOG.info("Scanned {} classes in {} ms, known library packages are excluded", scanResult.getAllClasses().size(), System.currentTimeMillis() - start);
        LOG.debug("Excluded packages from classpath scan: {}", String.join(", ", Const.SCAN_REJECTED_PACKAGES));

        return scanResult;
    }

    private static Class<?> loadClass(ClassInfo classInfo) {
        var classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader == null) {
            classLoader = Application.class.getClassLoader();
        }

        try {
            return Class.forName(classInfo.getName(), false, classLoader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Failed to load class '" + classInfo.getName() + "'", e);
        }
    }

    public static void stopEmbeddedMongoDB() {
        module.stopEmbeddedMongoDB();
    }
}