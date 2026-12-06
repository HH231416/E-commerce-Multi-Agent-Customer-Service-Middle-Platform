package db.migration;

import java.util.*;
import org.flywaydb.core.api.migration.*;

/** 换货/补发无退款金额，保留历史迁移校验和，仅将金额下限扩展为零。 */
public class V5__NonFinancialAftersales extends BaseJavaMigration {
  @Override
  public void migrate(Context context) throws Exception {
    var connection = context.getConnection();
    List<String> names = new ArrayList<>();
    String sql =
        "select tc.constraint_name,cc.check_clause from information_schema.table_constraints tc"
            + " join information_schema.check_constraints cc on"
            + " cc.constraint_name=tc.constraint_name and cc.constraint_schema=tc.constraint_schema"
            + " where lower(tc.table_name)='aftersale_draft' and tc.constraint_type='CHECK'";
    try (var statement = connection.createStatement();
        var rs = statement.executeQuery(sql)) {
      while (rs.next()) {
        String clause =
            Objects.toString(rs.getString(2), "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\"()]", "");
        if (clause.contains("amount_minor>") && !clause.contains("amount_minor>="))
          names.add(rs.getString(1));
      }
    }
    for (String name : names) {
      if (!name.matches("[A-Za-z0-9_]+"))
        throw new IllegalStateException("Unexpected constraint identifier");
      try (var st = connection.createStatement()) {
        st.execute("alter table aftersale_draft drop constraint \"" + name + "\"");
      }
    }
    try (var st = connection.createStatement()) {
      st.execute(
          "alter table aftersale_draft add constraint ck_draft_nonnegative check(amount_minor>=0)");
    }
  }
}
