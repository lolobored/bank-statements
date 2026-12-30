package org.lolobored.bankstatements.service.rules.impl;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.lolobored.bankstatements.model.banktivity.BanktivityLine;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.ImportRule;
import org.lolobored.bankstatements.model.banktivity.TransactionTemplate;
import org.lolobored.bankstatements.service.banktivity.BanktivityService;
import org.lolobored.bankstatements.service.rules.CategorizationService;
import org.lolobored.bankstatements.service.rules.Categorizer;
import org.springframework.stereotype.Service;

@Service
public class CategorizationServiceImpl implements CategorizationService {

  private final BanktivityService banktivityService;
  private final RulesReportServiceImpl rulesReportService;

  public CategorizationServiceImpl(
      BanktivityService banktivityService, RulesReportServiceImpl rulesReportService) {
    this.banktivityService = banktivityService;
    this.rulesReportService = rulesReportService;
  }

  @Override
  public Categorizer load(List<String> banktivityAccounts, LocalDate since) {
    Map<String, List<BanktivityLine>> lines = new LinkedHashMap<>();
    for (String account : banktivityAccounts) {
      lines.put(account, banktivityService.lines(account, since));
    }
    List<ImportRule> rules = banktivityService.importRules();
    List<TransactionTemplate> templates = banktivityService.templates();
    List<Category> categories = banktivityService.categories();
    return new Categorizer(
        rules,
        templates,
        categories,
        rulesReportService.analyse(lines, rules, templates, categories, since));
  }
}
