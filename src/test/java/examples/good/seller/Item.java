package examples.good.seller;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "items")
public class Item {}

@Entity
class OrderLine {}

@Entity(name = "labels")
@Table
class Tag {}
