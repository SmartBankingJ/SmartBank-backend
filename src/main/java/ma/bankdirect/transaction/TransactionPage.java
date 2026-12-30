package ma.bankdirect.transaction;

import java.util.List;
import ma.bankdirect.model.Transaction;

public record TransactionPage(List<Transaction> transactions, long page, int pageSize, long totalCount) {}
