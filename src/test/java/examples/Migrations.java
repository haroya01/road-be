package examples;

public class Migrations {
  public static final String OWNED =
      """
      -- CREATE TABLE fake (id int);
      CREATE /**/ TABLE IF NOT EXISTS `shop`.`items` (id int);
      ALTER TABLE items ADD FOREIGN KEY (id) REFERENCES external_table(id);
      INSERT INTO items VALUES ('ALTER TABLE fake');
      """;
  public static final String UNOWNED =
      """
      create table `missing_create` (id int);
      AlTeR
      TABLE shop.`missing_alter` ADD x int;
      """;
  public static final String LONG_INSERT =
      "INSERT INTO items VALUES ('" + "x".repeat(32000) + " CREATE TABLE fake');";
}
