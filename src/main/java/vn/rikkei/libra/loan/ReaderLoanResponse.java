package vn.rikkei.libra.loan;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** DTO trả về thông tin lượt mượn kèm trạng thái và phí trễ hạn cho bạn đọc. */
public record ReaderLoanResponse(
        Long id,
        Long bookId,
        String bookTitle,
        LocalDate borrowedAt,
        LocalDate dueDate,
        LocalDate returnedAt,
        Integer renewCount,
        String status,
        long overdueDays,
        long lateFee) {

    /** Tính trạng thái, số ngày trễ hạn và phí trễ hạn tại thời điểm {@code today}. */
    public static ReaderLoanResponse from(Loan loan, LocalDate today) {
        String status;
        long overdueDays;
        if (loan.getReturnedAt() != null) {
            status = "RETURNED";
            overdueDays = loan.getReturnedAt().isAfter(loan.getDueDate())
                    ? ChronoUnit.DAYS.between(loan.getDueDate(), loan.getReturnedAt())
                    : 0L;
        } else if (loan.getDueDate().isBefore(today)) {
            status = "OVERDUE";
            overdueDays = ChronoUnit.DAYS.between(loan.getDueDate(), today);
        } else {
            status = "ACTIVE";
            overdueDays = 0L;
        }
        long lateFee = overdueDays * LoanService.LATE_FEE_PER_DAY;
        int renewCount = loan.getRenewCount() == null ? 0 : loan.getRenewCount();
        return new ReaderLoanResponse(
                loan.getId(),
                loan.getBook().getId(),
                loan.getBook().getTitle(),
                loan.getBorrowedAt(),
                loan.getDueDate(),
                loan.getReturnedAt(),
                renewCount,
                status,
                overdueDays,
                lateFee);
    }
}
