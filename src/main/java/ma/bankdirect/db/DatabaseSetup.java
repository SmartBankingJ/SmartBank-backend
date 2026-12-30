package ma.bankdirect.db;

import java.sql.*;
import ma.bankdirect.config.AppConfig;

/** Explicit developer commands. */
public final class DatabaseSetup {
    public static void main(String[] args) throws Exception {
        String command=args.length==0?"--check":args[0];
        if(!java.util.Set.of("--check","--migrate","--init-demo").contains(command))
            throw new IllegalArgumentException("Use --check, --migrate or --init-demo");
        try(Connection c=DatabaseBootstrap.openOrCreateDatabase(
                AppConfig.get("db.url"), AppConfig.get("db.user"), AppConfig.get("db.password"))) {
            if(command.equals("--check")) {
                try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT 1")){r.next();}
                System.out.println("Database connection OK.");return;
            }
            if(command.equals("--init-demo")) {
                DatabaseBootstrap.bootstrapSchemaAndUsers(c);
                System.out.println("Demo database and default users (karim, demo) ready.");
            } else {
                DatabaseBootstrap.runSqlScript(c,"/sql/schema.sql");
                AuthSchema.migrate(c);
                ProductsSchema.migrate(c);
                System.out.println("Additive authentication and customer Menu migrations completed. Banking records preserved.");
            }
        } catch(SQLException e) {
            System.err.println("Database setup failed (SQL state: "+e.getSQLState()+"). Check local SMARTBANK_DB_* configuration and database permissions.");
            System.exit(1);
        }
    }
}
