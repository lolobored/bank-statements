package org.lolobored.banktivitysync.service.filter;

import java.time.LocalDate;
import java.util.List;
import org.lolobored.banktivitysync.model.Statement;

public interface StatementsFilterService {
  List<Statement> filterStatements(List<Statement> statements, LocalDate startingDate);
}
