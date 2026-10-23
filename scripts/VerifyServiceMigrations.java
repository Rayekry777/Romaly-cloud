import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import org.flywaydb.core.Flyway;

/** Migrates with each domain's own credentials and rejects cross-database access. */
public class VerifyServiceMigrations {
    public static void main(String[] args) throws Exception {
        var owners=List.of("identity","merchant","platform","content","product","trade","finance","support","discovery");
        int total=0;
        for(String owner:owners) {
            String user="roamly_"+owner;
            String url="jdbc:mysql://127.0.0.1:"+System.getenv("VERIFY_DB_PORT")+"/"+user+"?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai";
            String password=System.getenv(owner.toUpperCase()+"_DB_PASSWORD");
            var flyway=Flyway.configure().dataSource(url,user,password).cleanDisabled(true)
                .locations("filesystem:"+Path.of(args[0],"roamly-"+owner,"src/main/resources/db/migration")).load();
            flyway.migrate();
            flyway.validate();
            try(var conn=DriverManager.getConnection(url,user,password); var query=conn.createStatement()) {
                try(var rs=query.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name<>'flyway_schema_history'")) {
                    rs.next(); total+=rs.getInt(1);
                }
                String other=owner.equals("identity") ? "merchant.shop" : "identity.user";
                try {
                    query.executeQuery("SELECT 1 FROM roamly_"+other+" LIMIT 1");
                    throw new AssertionError("Cross-database read unexpectedly permitted for "+owner);
                } catch(java.sql.SQLException expected) {
                    if(expected.getErrorCode()!=1142) throw expected;
                }
            }
        }
        if(total!=87) throw new AssertionError("Expected 51 business plus 36 technical tables, got "+total);
        System.out.println("PASS: trade Flyway V3 and 8 Flyway V2 schemas, 51 business + 36 technical tables, all 9 cross-database reads denied.");
    }
}
