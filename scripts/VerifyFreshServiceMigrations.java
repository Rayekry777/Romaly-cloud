import java.nio.file.Path;
import java.sql.DriverManager;
import org.flywaydb.core.Flyway;

/** Migrates one disposable empty service database with its least-privilege account. */
public class VerifyFreshServiceMigrations {
    public static void main(String[] args) throws Exception {
        if (args.length != 6) {
            throw new IllegalArgumentException(
                "Expected root, port, owner, database, user and table count");
        }
        var root = Path.of(args[0]);
        var port = Integer.parseInt(args[1]);
        var owner = args[2];
        var database = args[3];
        var user = args[4];
        var expectedTables = Integer.parseInt(args[5]);
        var password = System.getenv("FRESH_DB_PASSWORD");
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("FRESH_DB_PASSWORD is required");
        }
        var url = "jdbc:mysql://127.0.0.1:" + port + "/" + database
            + "?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai";
        var flyway = Flyway.configure()
            .dataSource(url, user, password)
            .cleanDisabled(true)
            .locations("filesystem:" + root.resolve("roamly-" + owner)
                .resolve("src/main/resources/db/migration"))
            .load();
        flyway.migrate();
        flyway.validate();
        try (var connection = DriverManager.getConnection(url, user, password);
             var statement = connection.createStatement();
             var rows = statement.executeQuery(
                 "SELECT COUNT(*) FROM information_schema.tables "
                     + "WHERE table_schema=DATABASE() AND table_name<>'flyway_schema_history'")) {
            rows.next();
            if (rows.getInt(1) != expectedTables) {
                throw new AssertionError("Fresh table count differs for " + owner);
            }
        }
    }
}
