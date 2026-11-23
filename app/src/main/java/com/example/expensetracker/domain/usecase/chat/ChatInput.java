package com.example.expensetracker.domain.usecase.chat;

final class ChatInput {
    private static final int MAX_PAGE_SIZE = 50;

    static final String INVALID_SESSION = "Phiên chat không hợp lệ.";
    static final String INVALID_PAGE = "Số trang phải lớn hơn 0 và kích thước trang phải từ 1 đến "
            + MAX_PAGE_SIZE + ".";

    private ChatInput() {
    }

    static boolean isValidPage(int page, int pageSize) {
        return page > 0 && pageSize > 0 && pageSize <= MAX_PAGE_SIZE;
    }

    static int trimmedLength(String value) {
        if (value == null) {
            return 0;
        }
        int start = 0;
        int end = value.length();
        while (start < end && isServerWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isServerWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return end - start;
    }

    // Match the whitespace used by .NET string.Trim when measuring chat input.
    private static boolean isServerWhitespace(char value) {
        return Character.isSpaceChar(value) || (value >= '\t' && value <= '\r') || value == 0x85;
    }
}
