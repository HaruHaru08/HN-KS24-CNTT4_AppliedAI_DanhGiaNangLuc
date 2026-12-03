package vn.rikkei.libra.loan;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.common.BadRequestException;
import vn.rikkei.libra.common.BusinessException;
import vn.rikkei.libra.common.ResourceNotFoundException;

@Service
@Transactional
public class LoanService {

    /** Mỗi lượt mượn được giữ sách 14 ngày. */
    public static final int LOAN_DAYS = 14;
    /** Mỗi lần gia hạn cộng thêm 7 ngày. */
    public static final int RENEW_DAYS = 7;
    /** Số lần gia hạn tối đa cho mỗi lượt mượn. */
    public static final int MAX_RENEW_COUNT = 2;
    /** Phí trễ hạn mỗi ngày (đồng). */
    public static final long LATE_FEE_PER_DAY = 5_000L;
    private static final Set<String> VALID_STATUSES = Set.of("RETURNED", "OVERDUE", "ACTIVE");

    private final LoanRepository loanRepository;
    private final BookRepository bookRepository;

    public LoanService(LoanRepository loanRepository, BookRepository bookRepository) {
        this.loanRepository = loanRepository;
        this.bookRepository = bookRepository;
    }

    public LoanResponse borrow(CreateLoanRequest req) {
        Book book = bookRepository.findById(req.bookId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sách id=" + req.bookId()));
        if (book.getAvailableCopies() <= 0) {
            throw new BusinessException(HttpStatus.CONFLICT, "NO_COPY_AVAILABLE", "Sách đã được mượn hết");
        }
        book.setAvailableCopies(book.getAvailableCopies() - 1);
        Loan loan = new Loan();
        loan.setBook(book);
        loan.setReaderEmail(req.readerEmail().trim().toLowerCase());
        LocalDate today = LocalDate.now();
        loan.setBorrowedAt(today);
        loan.setDueDate(today.plusDays(LOAN_DAYS));
        return LoanResponse.from(loanRepository.save(loan));
    }

    public LoanResponse returnBook(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        loan.setReturnedAt(LocalDate.now());
        Book book = loan.getBook();
        book.setAvailableCopies(book.getAvailableCopies() + 1);
        return LoanResponse.from(loan);
    }

    /** Gia hạn lượt mượn thêm 7 ngày nếu chưa trả, chưa quá hạn và chưa vượt giới hạn 2 lần. */
    public LoanResponse renew(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        LocalDate today = LocalDate.now();
        if (loan.getDueDate().isBefore(today)) {
            throw new BusinessException(HttpStatus.CONFLICT, "OVERDUE", "Lượt mượn đã quá hạn, không thể gia hạn");
        }
        int currentRenewCount = loan.getRenewCount() == null ? 0 : loan.getRenewCount();
        if (currentRenewCount >= MAX_RENEW_COUNT) {
            throw new BusinessException(HttpStatus.CONFLICT, "RENEW_LIMIT", "Lượt mượn đã đạt giới hạn gia hạn");
        }
        loan.setDueDate(loan.getDueDate().plusDays(RENEW_DAYS));
        loan.setRenewCount(currentRenewCount + 1);
        return LoanResponse.from(loan);
    }

    /** Lấy danh sách lượt mượn của bạn đọc, sắp theo dueDate tăng dần (cùng ngày thì theo id). */
    @Transactional(readOnly = true)
    public List<ReaderLoanResponse> getReaderLoans(String email, String status) {
        String normalizedStatus = normalizeStatusFilter(status);
        LocalDate today = LocalDate.now();
        List<ReaderLoanResponse> loans = loanRepository
                .findByReaderEmailIgnoreCaseOrderByDueDateAscIdAsc(email.trim())
                .stream()
                .map(loan -> ReaderLoanResponse.from(loan, today))
                .toList();
        if (normalizedStatus == null) {
            return loans;
        }
        return loans.stream()
                .filter(item -> item.status().equals(normalizedStatus))
                .toList();
    }

    private String normalizeStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (!VALID_STATUSES.contains(normalized)) {
            throw new BadRequestException("status chỉ chấp nhận RETURNED, OVERDUE hoặc ACTIVE");
        }
        return normalized;
    }
}
