package it.gov.pagopa.receipt.pdf.service.service.impl;

import io.quarkus.test.junit.QuarkusTest;
import it.gov.pagopa.receipt.pdf.service.client.CartReceiptCosmosClient;
import it.gov.pagopa.receipt.pdf.service.client.ReceiptBlobClient;
import it.gov.pagopa.receipt.pdf.service.client.ReceiptCosmosClient;
import it.gov.pagopa.receipt.pdf.service.client.ReceiptPdfGeneratorClient;
import it.gov.pagopa.receipt.pdf.service.enumeration.AppErrorCodeEnum;
import it.gov.pagopa.receipt.pdf.service.enumeration.ReceiptStatusType;
import it.gov.pagopa.receipt.pdf.service.exception.*;
import it.gov.pagopa.receipt.pdf.service.model.SearchTokenResponse;
import it.gov.pagopa.receipt.pdf.service.model.cart.CartForReceipt;
import it.gov.pagopa.receipt.pdf.service.model.cart.CartPayment;
import it.gov.pagopa.receipt.pdf.service.model.cart.CartStatusType;
import it.gov.pagopa.receipt.pdf.service.model.cart.Payload;
import it.gov.pagopa.receipt.pdf.service.model.receipt.EventData;
import it.gov.pagopa.receipt.pdf.service.model.receipt.ReasonError;
import it.gov.pagopa.receipt.pdf.service.model.receipt.Receipt;
import it.gov.pagopa.receipt.pdf.service.model.receipt.ReceiptMetadata;
import lombok.SneakyThrows;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static it.gov.pagopa.receipt.pdf.service.enumeration.AppErrorCodeEnum.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@QuarkusTest
class PdfServiceTest {
    private static final String GENERIC_EVENT_ID = "eventId";
    private static final String THIRD_PARTY_ID_RECEIPT = GENERIC_EVENT_ID;
    private static final String DEBTOR_1_EVENT_ID = "eventId1";
    private static final String DEBTOR_2_EVENT_ID = "eventId2";
    private static final String CART_ID = "cartId";
    private static final String THIRD_PARTY_ID_CART_PAYER = CART_ID + "_CART_";
    private static final String THIRD_PARTY_ID_CART_DEBTOR_1 = CART_ID + "_CART_" + DEBTOR_1_EVENT_ID;
    private static final String THIRD_PARTY_ID_CART_DEBTOR_2 = CART_ID + "_CART_" + DEBTOR_2_EVENT_ID;
    private static final String THIRD_PARTY_ID_CART_INVALID_BIZ_EVENT = CART_ID + "_CART_invalidBizEvent";
    private static final String PAYER_FISCAL_CODE = "payer";
    private static final String PAYER_FISCAL_CODE_TOKENIZED = "payerTokenized";
    private static final String DEBTOR_FISCAL_CODE_1 = "debtor1";
    private static final String DEBTOR_FISCAL_CODE_2 = "debtor2";
    private static final String DEBTOR_FISCAL_CODE_1_TOKENIZED = "debtor1Tokenized";
    private static final String DEBTOR_FISCAL_CODE_2_TOKENIZED = "debtor2Tokenized";
    private static final String ATTACHMENT_NAME_PAYER = "attachmentNamePayer";
    private static final String ATTACHMENT_NAME_DEBTOR_1 = "attachmentNameDebtor1";
    private static final String ATTACHMENT_NAME_DEBTOR_2 = "attachmentNameDebtor2";
    public static final int ERROR_CODE_RETRYABLE = 900;
    public static final int ERROR_CODE_CRITICAL = 903;
    public static final String INVALID_FISCAL_CODE = "invalidFiscalCode";
    public static final String INVALID_FISCAL_CODE_TOKENIZED = "invalidFiscalCodeTokenized";

    @Mock
    private ReceiptCosmosClient receiptCosmosClient;
    @Mock
    private CartReceiptCosmosClient cartReceiptCosmosClient;
    @Mock
    private TokenizerService tokenizerService;
    @Mock
    private ReceiptBlobClient receiptBlobClient;
    private ReceiptPdfGeneratorClient generatorClient;

    private PdfService sut;

    @BeforeEach
    void setUp() {
        receiptCosmosClient = mock(ReceiptCosmosClient.class);
        cartReceiptCosmosClient = mock(CartReceiptCosmosClient.class);
        tokenizerService = mock(TokenizerService.class);
        receiptBlobClient = mock(ReceiptBlobClient.class);
        generatorClient = mock(ReceiptPdfGeneratorClient.class);
        when(generatorClient.regenerateReceipt(anyString())).thenAnswer(invocation -> Response.serverError().build());
        when(generatorClient.regenerateCart(anyString())).thenAnswer(invocation -> Response.serverError().build());

        sut = new PdfService(receiptCosmosClient, cartReceiptCosmosClient, tokenizerService, receiptBlobClient, generatorClient);
    }

    @Test
    @SneakyThrows
    void regeneratesSingleReceiptAndRetrievesFreshAttachment() {
        when(generatorClient.regenerateReceipt(GENERIC_EVENT_ID)).thenAnswer(invocation -> Response.ok().build());
        when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID))
                .thenReturn(getReceipt(ReceiptStatusType.FAILED, ERROR_CODE_CRITICAL, null))
                .thenReturn(getReceipt(ReceiptStatusType.FAILED, ERROR_CODE_CRITICAL, null))
                .thenReturn(getReceipt(ReceiptStatusType.GENERATED, null, null));
        SearchTokenResponse token = new SearchTokenResponse();
        token.setToken(PAYER_FISCAL_CODE_TOKENIZED);
        when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(token);
        when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER))
                .thenReturn(new ByteArrayInputStream("pdf".getBytes(StandardCharsets.UTF_8)));

        assertEquals(ATTACHMENT_NAME_PAYER, sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE).getAttachmentName());
        verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
        verify(generatorClient, never()).regenerateCart(anyString());
        verify(receiptCosmosClient, times(3)).getReceiptDocument(GENERIC_EVENT_ID);
    }

    @Test
    @SneakyThrows
    void regeneratesCartUsingCartIdAndRetriesOnlyOnce() {
        when(generatorClient.regenerateCart(CART_ID)).thenAnswer(invocation -> Response.ok().build());
        CartForReceipt cart = CartForReceipt.builder()
                .status(CartStatusType.FAILED)
                .payload(Payload.builder()
                        .payerFiscalCode(PAYER_FISCAL_CODE_TOKENIZED)
                        .reasonErrPayer(ReasonError.builder().code(ERROR_CODE_CRITICAL).build()).build())
                .build();
        when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
        mockFiscalCode(PAYER_FISCAL_CODE, PAYER_FISCAL_CODE_TOKENIZED);

        InvalidCartException failure = assertThrows(InvalidCartException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_1, PAYER_FISCAL_CODE));
        assertEquals(PDFS_716, failure.getErrorCode());
        verify(generatorClient).regenerateCart(CART_ID);
        verify(generatorClient, never()).regenerateReceipt(anyString());
        verify(cartReceiptCosmosClient, times(3)).getCartForReceiptDocument(CART_ID);
    }

    @Test
    @SneakyThrows
    void regeneratesCartAndRetrievesFreshPayerAttachment() {
        when(generatorClient.regenerateCart(CART_ID)).thenAnswer(invocation -> Response.ok().build());
        CartForReceipt cart = CartForReceipt.builder()
                .status(CartStatusType.GENERATED)
                .payload(Payload.builder().payerFiscalCode(PAYER_FISCAL_CODE_TOKENIZED)
                        .mdAttachPayer(ReceiptMetadata.builder().name(ATTACHMENT_NAME_PAYER).build()).build())
                .build();
        when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID))
                .thenReturn(CartForReceipt.builder()
                        .status(CartStatusType.FAILED)
                        .payload(Payload.builder()
                                .payerFiscalCode(PAYER_FISCAL_CODE_TOKENIZED)
                                .reasonErrPayer(ReasonError.builder().code(ERROR_CODE_CRITICAL).build()).build())
                        .build())
                .thenReturn(cart);
        SearchTokenResponse token = new SearchTokenResponse();
        token.setToken(PAYER_FISCAL_CODE_TOKENIZED);
        when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(token);
        when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER))
                .thenReturn(new ByteArrayInputStream("pdf".getBytes(StandardCharsets.UTF_8)));

        assertEquals(ATTACHMENT_NAME_PAYER, sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE).getAttachmentName());
        verify(generatorClient).regenerateCart(CART_ID);
        verify(cartReceiptCosmosClient, times(3)).getCartForReceiptDocument(CART_ID);
    }

    @Test
    @SneakyThrows
    void doesNotRegenerateAfterBlobFailure() {
        when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID))
                .thenReturn(getReceipt(ReceiptStatusType.GENERATED, null, null));
        SearchTokenResponse token = new SearchTokenResponse();
        token.setToken(PAYER_FISCAL_CODE_TOKENIZED);
        when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(token);
        BlobStorageClientException failure = new BlobStorageClientException(PDFS_716, "blob unavailable");
        when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER)).thenThrow(failure);

        assertSame(failure, assertThrows(BlobStorageClientException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)));
        verifyNoInteractions(generatorClient);
        verify(receiptCosmosClient).getReceiptDocument(GENERIC_EVENT_ID);
        verify(receiptBlobClient).getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER);
    }

    @ParameterizedTest
    @EnumSource(value = AppErrorCodeEnum.class, names = {"PDFS_716", "PDFS_800"})
    @SneakyThrows
    void doesNotRegenerateWhenReceiptIsNotFound(AppErrorCodeEnum errorCode) {
        ReceiptNotFoundException failure = new ReceiptNotFoundException(errorCode, "not found");
        when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenThrow(failure);

        assertSame(failure, assertThrows(ReceiptNotFoundException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)));
        verifyNoInteractions(generatorClient, tokenizerService, receiptBlobClient, cartReceiptCosmosClient);
        verify(receiptCosmosClient).getReceiptDocument(GENERIC_EVENT_ID);
    }

    @ParameterizedTest
    @EnumSource(value = AppErrorCodeEnum.class, names = {"PDFS_716", "PDFS_801"})
    @SneakyThrows
    void doesNotRegenerateWhenCartIsNotFound(AppErrorCodeEnum errorCode) {
        CartNotFoundException failure = new CartNotFoundException(errorCode, "not found");
        when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenThrow(failure);

        assertSame(failure, assertThrows(CartNotFoundException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)));
        verifyNoInteractions(generatorClient, tokenizerService, receiptBlobClient, receiptCosmosClient);
        verify(cartReceiptCosmosClient).getCartForReceiptDocument(CART_ID);
    }

    @Test
    @SneakyThrows
    void preservesOriginalErrorWhenGeneratorFails() {
        RuntimeException generatorFailure = new RuntimeException("generator unavailable");
        when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID))
                .thenReturn(getReceipt(ReceiptStatusType.FAILED, ERROR_CODE_CRITICAL, null));
        mockFiscalCode(PAYER_FISCAL_CODE, PAYER_FISCAL_CODE_TOKENIZED);
        when(generatorClient.regenerateReceipt(GENERIC_EVENT_ID)).thenThrow(generatorFailure);

        InvalidReceiptException failure = assertThrows(InvalidReceiptException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE));
        assertEquals(PDFS_716, failure.getErrorCode());
        assertArrayEquals(new Throwable[]{generatorFailure}, failure.getSuppressed());
        verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
        verify(receiptCosmosClient, times(2)).getReceiptDocument(GENERIC_EVENT_ID);
    }

    @ParameterizedTest
    @EnumSource(value = ReceiptStatusType.class, names = {"GENERATED", "NOT_QUEUE_SENT", "FAILED", "TO_REVIEW"})
    @SneakyThrows
    void doesNotRegenerateReceiptForAuthorizationFailure(ReceiptStatusType status) {
        when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID))
                .thenReturn(getReceipt(status, ERROR_CODE_CRITICAL, ERROR_CODE_CRITICAL));
        SearchTokenResponse token = new SearchTokenResponse();
        token.setToken(INVALID_FISCAL_CODE_TOKENIZED);
        when(tokenizerService.getSearchTokenResponse(INVALID_FISCAL_CODE)).thenReturn(token);

        FiscalCodeNotAuthorizedException failure = assertThrows(FiscalCodeNotAuthorizedException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, INVALID_FISCAL_CODE));
        assertEquals(PDFS_706, failure.getErrorCode());
        verifyNoInteractions(generatorClient, receiptBlobClient);
        verify(receiptCosmosClient, times(2)).getReceiptDocument(GENERIC_EVENT_ID);
        verify(tokenizerService, times(status == ReceiptStatusType.GENERATED ? 2 : 1))
                .getSearchTokenResponse(INVALID_FISCAL_CODE);
    }

    @ParameterizedTest
    @EnumSource(value = CartStatusType.class, names = {"GENERATED", "NOT_QUEUE_SENT", "FAILED", "TO_REVIEW"})
    @SneakyThrows
    void doesNotRegenerateCartForAuthorizationFailure(CartStatusType status) {
        CartForReceipt cart = CartForReceipt.builder()
                .status(status)
                .payload(Payload.builder().payerFiscalCode(PAYER_FISCAL_CODE_TOKENIZED)
                        .reasonErrPayer(ReasonError.builder().code(ERROR_CODE_CRITICAL).build())
                        .cart(List.of(CartPayment.builder()
                                .debtorFiscalCode(DEBTOR_FISCAL_CODE_1_TOKENIZED)
                                .bizEventId(DEBTOR_1_EVENT_ID)
                                .reasonErrDebtor(ReasonError.builder().code(ERROR_CODE_CRITICAL).build())
                                .build())).build())
                .build();
        when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
        SearchTokenResponse token = new SearchTokenResponse();
        token.setToken(INVALID_FISCAL_CODE_TOKENIZED);
        when(tokenizerService.getSearchTokenResponse(INVALID_FISCAL_CODE)).thenReturn(token);

        FiscalCodeNotAuthorizedException failure = assertThrows(FiscalCodeNotAuthorizedException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_1, INVALID_FISCAL_CODE));
        assertEquals(PDFS_706, failure.getErrorCode());
        verifyNoInteractions(generatorClient, receiptBlobClient);
        verify(tokenizerService, times(status == CartStatusType.GENERATED ? 2 : 1))
                .getSearchTokenResponse(INVALID_FISCAL_CODE);
        verify(tokenizerService, times(status == CartStatusType.GENERATED ? 2 : 1))
                .getSearchTokenResponse(INVALID_FISCAL_CODE);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @SneakyThrows
    void doesNotRegenerateFailedCartWithoutMatchingDebtor(List<CartPayment> payments) {
        CartForReceipt cart = CartForReceipt.builder()
                .status(CartStatusType.FAILED)
                .payload(Payload.builder().payerFiscalCode(PAYER_FISCAL_CODE_TOKENIZED)
                        .reasonErrPayer(ReasonError.builder().code(ERROR_CODE_CRITICAL).build())
                        .cart(payments).build())
                .build();
        when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
        mockFiscalCode(DEBTOR_FISCAL_CODE_1, DEBTOR_FISCAL_CODE_1_TOKENIZED);

        FiscalCodeNotAuthorizedException failure = assertThrows(FiscalCodeNotAuthorizedException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_1, DEBTOR_FISCAL_CODE_1));

        assertEquals(PDFS_706, failure.getErrorCode());
        verifyNoInteractions(generatorClient, receiptBlobClient);
        verify(cartReceiptCosmosClient, times(2)).getCartForReceiptDocument(CART_ID);
    }

    private void mockFiscalCode(String fiscalCode, String token) throws FiscalCodeNotAuthorizedException {
        SearchTokenResponse response = new SearchTokenResponse();
        response.setToken(token);
        when(tokenizerService.getSearchTokenResponse(fiscalCode)).thenReturn(response);
    }

    @ParameterizedTest
    @EnumSource(value = AppErrorCodeEnum.class, names = {"PDFS_714", "PDFS_715", "PDFS_800"})
    @SneakyThrows
    void doesNotRegenerateReceiptWhenInvalidReceiptErrorCodeIsNot716Or706(AppErrorCodeEnum errorCode) {
        InvalidReceiptException failure = new InvalidReceiptException(errorCode, "invalid receipt");
        when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenAnswer(invocation -> {
            throw failure;
        });

        assertSame(failure, assertThrows(InvalidReceiptException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)));
        verifyNoInteractions(generatorClient, tokenizerService, receiptBlobClient, cartReceiptCosmosClient);
        verify(receiptCosmosClient).getReceiptDocument(GENERIC_EVENT_ID);
    }

    @ParameterizedTest
    @EnumSource(value = AppErrorCodeEnum.class, names = {"PDFS_714", "PDFS_715", "PDFS_800"})
    @SneakyThrows
    void doesNotRegenerateCartWhenInvalidCartErrorCodeIsNot716Or706(AppErrorCodeEnum errorCode) {
        InvalidCartException failure = new InvalidCartException(errorCode, "invalid cart");
        when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenAnswer(invocation -> {
            throw failure;
        });

        assertSame(failure, assertThrows(InvalidCartException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)));
        verifyNoInteractions(generatorClient, tokenizerService, receiptBlobClient, receiptCosmosClient);
        verify(cartReceiptCosmosClient).getCartForReceiptDocument(CART_ID);
    }

    @Test
    @SneakyThrows
    void regeneratesReceiptWhenInvalidReceiptErrorCodeIs706() {
        InvalidReceiptException failure = new InvalidReceiptException(PDFS_706, "invalid receipt");
        when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID))
                .thenAnswer(invocation -> {
                    throw failure;
                })
                .thenReturn(getReceipt(ReceiptStatusType.GENERATED, null, null));
        when(generatorClient.regenerateReceipt(GENERIC_EVENT_ID)).thenAnswer(invocation -> Response.ok().build());
        mockFiscalCode(PAYER_FISCAL_CODE, PAYER_FISCAL_CODE_TOKENIZED);
        when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER))
                .thenReturn(new ByteArrayInputStream("pdf".getBytes(StandardCharsets.UTF_8)));

        assertEquals(ATTACHMENT_NAME_PAYER,
                sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE).getAttachmentName());
        verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
    }

    @Test
    @SneakyThrows
    void regeneratesCartWhenInvalidCartErrorCodeIs706() {
        InvalidCartException failure = new InvalidCartException(PDFS_706, "invalid cart");
        CartForReceipt generatedCart = CartForReceipt.builder()
                .status(CartStatusType.GENERATED)
                .payload(Payload.builder().payerFiscalCode(PAYER_FISCAL_CODE_TOKENIZED)
                        .mdAttachPayer(ReceiptMetadata.builder().name(ATTACHMENT_NAME_PAYER).build()).build())
                .build();
        when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID))
                .thenAnswer(invocation -> {
                    throw failure;
                })
                .thenReturn(generatedCart);
        when(generatorClient.regenerateCart(CART_ID)).thenAnswer(invocation -> Response.ok().build());
        mockFiscalCode(PAYER_FISCAL_CODE, PAYER_FISCAL_CODE_TOKENIZED);
        when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER))
                .thenReturn(new ByteArrayInputStream("pdf".getBytes(StandardCharsets.UTF_8)));

        assertEquals(ATTACHMENT_NAME_PAYER,
                sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE).getAttachmentName());
        verify(generatorClient).regenerateCart(CART_ID);
        verify(generatorClient, never()).regenerateReceipt(anyString());
    }

    @Test
    @SneakyThrows
    void throwsOriginal706WhenRegenerationFails() {
        InvalidReceiptException failure = new InvalidReceiptException(PDFS_706, "invalid receipt");
        when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID))
                .thenAnswer(invocation -> {
                    throw failure;
                })
                .thenReturn(getReceipt(ReceiptStatusType.GENERATED, null, null));
        mockFiscalCode(PAYER_FISCAL_CODE, PAYER_FISCAL_CODE_TOKENIZED);

        assertSame(failure, assertThrows(InvalidReceiptException.class,
                () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)));
        assertEquals(PDFS_706, failure.getErrorCode());
        verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
        verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
    }

    @Nested
    @DisplayName("Receipt")
    class ReceiptTests {
        @ParameterizedTest
        @EnumSource(value = ReceiptStatusType.class, names = {
                "GENERATED",
                "SIGNED",
                "IO_NOTIFIED",
                "IO_ERROR_TO_NOTIFY",
                "IO_NOTIFIER_RETRY",
                "UNABLE_TO_SEND",
                "NOT_TO_NOTIFY"
        })
        void getReceiptPdf_Receipt_Payer_OK(ReceiptStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(status, null, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(PAYER_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(searchTokenResponse);

            when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER)).thenReturn(new ByteArrayInputStream("temp".getBytes(StandardCharsets.UTF_8)));

            assertDoesNotThrow(() -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE));
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = ReceiptStatusType.class, names = {
                "GENERATED",
                "SIGNED",
                "IO_NOTIFIED",
                "IO_ERROR_TO_NOTIFY",
                "IO_NOTIFIER_RETRY",
                "UNABLE_TO_SEND",
                "NOT_TO_NOTIFY"
        })
        void getReceiptPdf_Receipt_Debtor_OK(ReceiptStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(status, null, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(DEBTOR_FISCAL_CODE_1_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(DEBTOR_FISCAL_CODE_1)).thenReturn(searchTokenResponse);

            when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_DEBTOR_1)).thenReturn(new ByteArrayInputStream("temp".getBytes(StandardCharsets.UTF_8)));

            assertDoesNotThrow(() -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, DEBTOR_FISCAL_CODE_1));
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
        }

        @ParameterizedTest
        @SneakyThrows
        @EnumSource(value = ReceiptStatusType.class, names = {
                "INSERTED",
                "RETRY"
        })
        void getReceiptPdf_Receipt_KO_Still_Generating(ReceiptStatusType status) {
            Receipt receipt = getReceipt(status, null, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_714, exception.getErrorCode());

            verify(tokenizerService, never()).getSearchTokenResponse(anyString());
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @SneakyThrows
        @EnumSource(value = ReceiptStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Receipt_KO_RetryableFailure(ReceiptStatusType status) {
            Receipt receipt = getReceipt(status, ERROR_CODE_RETRYABLE, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_715, exception.getErrorCode());

            verify(tokenizerService, never()).getSearchTokenResponse(anyString());
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = ReceiptStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Receipt_KO_CriticalFailure_Payer(ReceiptStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(status, ERROR_CODE_CRITICAL, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);
            mockFiscalCode(PAYER_FISCAL_CODE, PAYER_FISCAL_CODE_TOKENIZED);

            InvalidReceiptException exception = assertThrows(
                    InvalidReceiptException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(tokenizerService).getSearchTokenResponse(PAYER_FISCAL_CODE);
            verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = ReceiptStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Receipt_KO_CriticalFailure_Debtor(ReceiptStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(status, null, ERROR_CODE_CRITICAL);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);
            mockFiscalCode(DEBTOR_FISCAL_CODE_1, DEBTOR_FISCAL_CODE_1_TOKENIZED);

            InvalidReceiptException exception = assertThrows(
                    InvalidReceiptException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, DEBTOR_FISCAL_CODE_1)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(tokenizerService).getSearchTokenResponse(DEBTOR_FISCAL_CODE_1);
            verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = ReceiptStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Receipt_KO_OneCriticalFailure_OneRetryableFailure(ReceiptStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(status, ERROR_CODE_RETRYABLE, ERROR_CODE_CRITICAL);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);
            mockFiscalCode(DEBTOR_FISCAL_CODE_1, DEBTOR_FISCAL_CODE_1_TOKENIZED);

            InvalidReceiptException exception = assertThrows(
                    InvalidReceiptException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, DEBTOR_FISCAL_CODE_1)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(tokenizerService).getSearchTokenResponse(DEBTOR_FISCAL_CODE_1);
            verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @SneakyThrows
        @EnumSource(value = ReceiptStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Receipt_KO_CriticalFailure_EmptyReasonErr(ReceiptStatusType status) {
            Receipt receipt = getReceipt(status, null, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, DEBTOR_FISCAL_CODE_1)
            );
            assertEquals(PDFS_715, exception.getErrorCode());

            verify(tokenizerService, never()).getSearchTokenResponse(anyString());
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = ReceiptStatusType.class, names = {"IO_NOTIFIED", "FAILED"})
        void getReceiptPdf_Receipt_KO_TokenizedFiscalCodeNotFound(ReceiptStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(status, ERROR_CODE_CRITICAL, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            doThrow(new FiscalCodeNotAuthorizedException(AppErrorCodeEnum.PDFS_700, "")).when(tokenizerService).getSearchTokenResponse(PAYER_FISCAL_CODE);

            FiscalCodeNotAuthorizedException exception = assertThrows(
                    FiscalCodeNotAuthorizedException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_700, exception.getErrorCode());

            verifyNoInteractions(generatorClient);
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @Test
        void getReceiptPdf_Receipt_KO_FiscalCodeNotFoundInReceipt() throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(ReceiptStatusType.IO_NOTIFIED, null, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(INVALID_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(INVALID_FISCAL_CODE)).thenReturn(searchTokenResponse);

            FiscalCodeNotAuthorizedException exception = assertThrows(
                    FiscalCodeNotAuthorizedException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, INVALID_FISCAL_CODE)
            );
            assertEquals(PDFS_706, exception.getErrorCode());

            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @Test
        void getReceiptPdf_Receipt_Payer_KO_MdAttachPayerNull() throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(ReceiptStatusType.IO_NOTIFIED, null, null);
            receipt.setMdAttachPayer(null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(PAYER_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(searchTokenResponse);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @Test
        @SneakyThrows
        void regeneratesReceiptWhenAttachmentMetadataIsMissing() {
            Receipt receipt = getReceipt(ReceiptStatusType.IO_NOTIFIED, null, null);
            receipt.setMdAttachPayer(null);
            Receipt regenerated = getReceipt(ReceiptStatusType.IO_NOTIFIED, null, null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt, receipt, regenerated);
            when(generatorClient.regenerateReceipt(GENERIC_EVENT_ID)).thenAnswer(invocation -> Response.ok().build());
            SearchTokenResponse token = new SearchTokenResponse();
            token.setToken(PAYER_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(token);
            when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER))
                    .thenReturn(new ByteArrayInputStream("pdf".getBytes(StandardCharsets.UTF_8)));

            assertEquals(ATTACHMENT_NAME_PAYER, sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE).getAttachmentName());
            verify(generatorClient).regenerateReceipt(GENERIC_EVENT_ID);
            verify(receiptCosmosClient, times(3)).getReceiptDocument(GENERIC_EVENT_ID);
            verify(receiptBlobClient).getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER);
        }

        @Test
        void getReceiptPdf_Receipt_Debtor_KO_MdAttachNull() throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(ReceiptStatusType.IO_NOTIFIED, null, null);
            receipt.setMdAttach(null);
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(DEBTOR_FISCAL_CODE_1_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(DEBTOR_FISCAL_CODE_1)).thenReturn(searchTokenResponse);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, DEBTOR_FISCAL_CODE_1)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {" "})
        void getReceiptPdf_Receipt_KO_AttachmentNameInvalid(String attachmentName) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            Receipt receipt = getReceipt(ReceiptStatusType.IO_NOTIFIED, null, null);
            receipt.setMdAttachPayer(ReceiptMetadata.builder().name(attachmentName).build());
            when(receiptCosmosClient.getReceiptDocument(GENERIC_EVENT_ID)).thenReturn(receipt);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(PAYER_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(searchTokenResponse);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_RECEIPT, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verifyNoInteractions(generatorClient);
            verify(receiptCosmosClient).getReceiptDocument(GENERIC_EVENT_ID);
            verify(cartReceiptCosmosClient, never()).getCartForReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

    }

    private Receipt getReceipt(ReceiptStatusType receiptStatusType, Integer errorCodePayer, Integer errorCodeDebtor) {
        return Receipt.builder()
                .eventId(GENERIC_EVENT_ID)
                .eventData(EventData.builder().payerFiscalCode(PAYER_FISCAL_CODE_TOKENIZED).debtorFiscalCode(DEBTOR_FISCAL_CODE_1_TOKENIZED).build())
                .mdAttachPayer(ReceiptMetadata.builder().name(ATTACHMENT_NAME_PAYER).build())
                .mdAttach(ReceiptMetadata.builder().name(ATTACHMENT_NAME_DEBTOR_1).build())
                .reasonErrPayer(errorCodePayer != null ? ReasonError.builder().code(errorCodePayer).build() : null)
                .reasonErr(errorCodeDebtor != null ? ReasonError.builder().code(errorCodeDebtor).build() : null)
                .status(receiptStatusType)
                .build();
    }

    @Nested
    @DisplayName("Cart")
    class CartTests {
        @ParameterizedTest
        @ValueSource(strings = {
                THIRD_PARTY_ID_CART_PAYER,
                THIRD_PARTY_ID_CART_DEBTOR_2,
                THIRD_PARTY_ID_CART_INVALID_BIZ_EVENT
        })
        @SneakyThrows
        void doesNotRegenerateFailedCartForMismatchedDebtorBizEvent(String thirdPartyId) {
            CartForReceipt cart = getCart(CartStatusType.FAILED, null, ERROR_CODE_CRITICAL, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
            mockFiscalCode(DEBTOR_FISCAL_CODE_1, DEBTOR_FISCAL_CODE_1_TOKENIZED);

            FiscalCodeNotAuthorizedException failure = assertThrows(FiscalCodeNotAuthorizedException.class,
                    () -> sut.getReceiptPdf(thirdPartyId, DEBTOR_FISCAL_CODE_1));

            assertEquals(PDFS_706, failure.getErrorCode());
            verifyNoInteractions(generatorClient, receiptBlobClient);
            verify(cartReceiptCosmosClient, times(2)).getCartForReceiptDocument(CART_ID);
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {
                "GENERATED",
                "SIGNED",
                "IO_NOTIFIED",
                "IO_ERROR_TO_NOTIFY",
                "IO_NOTIFIER_RETRY",
                "UNABLE_TO_SEND",
                "NOT_TO_NOTIFY"
        })
        void getReceiptPdf_Cart_Payer_OK(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, null, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(PAYER_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(searchTokenResponse);

            when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER)).thenReturn(new ByteArrayInputStream("temp".getBytes(StandardCharsets.UTF_8)));

            assertDoesNotThrow(() -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE));
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {
                "GENERATED",
                "SIGNED",
                "IO_NOTIFIED",
                "IO_ERROR_TO_NOTIFY",
                "IO_NOTIFIER_RETRY",
                "UNABLE_TO_SEND",
                "NOT_TO_NOTIFY"
        })
        void getReceiptPdf_Cart_Debtor1_OK(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, null, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(DEBTOR_FISCAL_CODE_1_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(DEBTOR_FISCAL_CODE_1)).thenReturn(searchTokenResponse);

            when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_DEBTOR_1)).thenReturn(new ByteArrayInputStream("temp".getBytes(StandardCharsets.UTF_8)));

            assertDoesNotThrow(() -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_1, DEBTOR_FISCAL_CODE_1));
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {
                "GENERATED",
                "SIGNED",
                "IO_NOTIFIED",
                "IO_ERROR_TO_NOTIFY",
                "IO_NOTIFIER_RETRY",
                "UNABLE_TO_SEND",
                "NOT_TO_NOTIFY"
        })
        void getReceiptPdf_Cart_Debtor2_OK(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, null, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(DEBTOR_FISCAL_CODE_2_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(DEBTOR_FISCAL_CODE_2)).thenReturn(searchTokenResponse);

            when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_DEBTOR_2)).thenReturn(new ByteArrayInputStream("temp".getBytes(StandardCharsets.UTF_8)));

            assertDoesNotThrow(() -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_2, DEBTOR_FISCAL_CODE_2));
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
        }

        @ParameterizedTest
        @SneakyThrows
        @EnumSource(value = CartStatusType.class, names = {
                "WAITING_FOR_BIZ_EVENT",
                "INSERTED",
                "RETRY"
        })
        void getReceiptPdf_Cart_KO_Still_Generating(CartStatusType status) {
            CartForReceipt cart = getCart(status, null, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_714, exception.getErrorCode());

            verify(tokenizerService, never()).getSearchTokenResponse(anyString());
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @SneakyThrows
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_KO_RetryableFailure(CartStatusType status) {
            CartForReceipt cart = getCart(status, ERROR_CODE_RETRYABLE, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_715, exception.getErrorCode());

            verify(tokenizerService, never()).getSearchTokenResponse(anyString());
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_Payer_KO_CriticalFailure(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, ERROR_CODE_CRITICAL, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
            mockFiscalCode(PAYER_FISCAL_CODE, PAYER_FISCAL_CODE_TOKENIZED);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(tokenizerService).getSearchTokenResponse(PAYER_FISCAL_CODE);
            verify(generatorClient).regenerateCart(CART_ID);
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_Debtor1_KO_CriticalFailure(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, null, ERROR_CODE_CRITICAL, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
            mockFiscalCode(DEBTOR_FISCAL_CODE_1, DEBTOR_FISCAL_CODE_1_TOKENIZED);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_1, DEBTOR_FISCAL_CODE_1)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(tokenizerService).getSearchTokenResponse(DEBTOR_FISCAL_CODE_1);
            verify(generatorClient).regenerateCart(CART_ID);
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_Debtor2_KO_CriticalFailure(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, null, null, ERROR_CODE_CRITICAL);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
            mockFiscalCode(DEBTOR_FISCAL_CODE_2, DEBTOR_FISCAL_CODE_2_TOKENIZED);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_2, DEBTOR_FISCAL_CODE_2)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(tokenizerService).getSearchTokenResponse(DEBTOR_FISCAL_CODE_2);
            verify(generatorClient).regenerateCart(CART_ID);
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @SneakyThrows
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_KO_EmptyReasonErr(CartStatusType status) {
            CartForReceipt cart = getCart(status, null, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_715, exception.getErrorCode());

            verify(tokenizerService, never()).getSearchTokenResponse(anyString());
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @SneakyThrows
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_KO_EmptyPayload(CartStatusType status) {
            CartForReceipt cart = getCart(status, null, null, null);
            cart.setPayload(null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_715, exception.getErrorCode());

            verify(tokenizerService, never()).getSearchTokenResponse(anyString());
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @SneakyThrows
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_KO_EmptyCart(CartStatusType status) {
            CartForReceipt cart = getCart(status, null, null, null);
            cart.getPayload().setCart(null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_715, exception.getErrorCode());

            verify(tokenizerService, never()).getSearchTokenResponse(anyString());
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_KO_PayerRetryableFailure_Debtor1CriticalFailure(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, ERROR_CODE_RETRYABLE, ERROR_CODE_CRITICAL, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
            mockFiscalCode(PAYER_FISCAL_CODE, PAYER_FISCAL_CODE_TOKENIZED);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(tokenizerService).getSearchTokenResponse(PAYER_FISCAL_CODE);
            verify(generatorClient).regenerateCart(CART_ID);
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {
                "NOT_QUEUE_SENT",
                "FAILED",
                "TO_REVIEW"
        })
        void getReceiptPdf_Cart_KO_Debtor1RetryableFailure_Debtor2CriticalFailure(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, null, ERROR_CODE_RETRYABLE, ERROR_CODE_CRITICAL);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);
            mockFiscalCode(DEBTOR_FISCAL_CODE_1, DEBTOR_FISCAL_CODE_1_TOKENIZED);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_1, DEBTOR_FISCAL_CODE_1)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(tokenizerService).getSearchTokenResponse(DEBTOR_FISCAL_CODE_1);
            verify(generatorClient).regenerateCart(CART_ID);
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @EnumSource(value = CartStatusType.class, names = {"IO_NOTIFIED", "FAILED"})
        void getReceiptPdf_Cart_KO_TokenizedFiscalCodeNotFound(CartStatusType status) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(status, ERROR_CODE_CRITICAL, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            doThrow(new FiscalCodeNotAuthorizedException(AppErrorCodeEnum.PDFS_700, "")).when(tokenizerService).getSearchTokenResponse(PAYER_FISCAL_CODE);

            FiscalCodeNotAuthorizedException exception = assertThrows(
                    FiscalCodeNotAuthorizedException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_700, exception.getErrorCode());

            verifyNoInteractions(generatorClient);
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @Test
        void getReceiptPdf_Cart_KO_FiscalCodeNotFoundInReceipt() throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(CartStatusType.IO_NOTIFIED, null, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(INVALID_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(INVALID_FISCAL_CODE)).thenReturn(searchTokenResponse);

            FiscalCodeNotAuthorizedException exception = assertThrows(
                    FiscalCodeNotAuthorizedException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, INVALID_FISCAL_CODE)
            );
            assertEquals(PDFS_706, exception.getErrorCode());

            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @Test
        void getReceiptPdf_Cart_KO_DebtorBizEventNotFoundInReceipt() throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(CartStatusType.IO_NOTIFIED, null, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(DEBTOR_FISCAL_CODE_1_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(DEBTOR_FISCAL_CODE_1)).thenReturn(searchTokenResponse);

            FiscalCodeNotAuthorizedException exception = assertThrows(
                    FiscalCodeNotAuthorizedException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_INVALID_BIZ_EVENT, DEBTOR_FISCAL_CODE_1)
            );
            assertEquals(PDFS_706, exception.getErrorCode());

            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @Test
        void getReceiptPdf_Cart_Payer_KO_MdAttachPayerNull() throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(CartStatusType.IO_NOTIFIED, null, null, null);
            cart.getPayload().setMdAttachPayer(null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(PAYER_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(searchTokenResponse);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(generatorClient).regenerateCart(CART_ID);
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @Test
        @SneakyThrows
        void regeneratesCartWhenAttachmentMetadataIsMissing() {
            CartForReceipt cart = getCart(CartStatusType.IO_NOTIFIED, null, null, null);
            cart.getPayload().setMdAttachPayer(null);
            CartForReceipt regenerated = getCart(CartStatusType.IO_NOTIFIED, null, null, null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart, cart, regenerated);
            when(generatorClient.regenerateCart(CART_ID)).thenAnswer(invocation -> Response.ok().build());
            SearchTokenResponse token = new SearchTokenResponse();
            token.setToken(PAYER_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(token);
            when(receiptBlobClient.getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER))
                    .thenReturn(new ByteArrayInputStream("pdf".getBytes(StandardCharsets.UTF_8)));

            assertEquals(ATTACHMENT_NAME_PAYER, sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE).getAttachmentName());
            verify(generatorClient).regenerateCart(CART_ID);
            verify(cartReceiptCosmosClient, times(3)).getCartForReceiptDocument(CART_ID);
            verify(receiptBlobClient).getAttachmentFromBlobStorage(ATTACHMENT_NAME_PAYER);
        }

        @Test
        void getReceiptPdf_Cart_Debtor1_KO_MdAttachNull() throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(CartStatusType.IO_NOTIFIED, null, null, null);
            cart.getPayload().getCart().get(0).setMdAttach(null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(DEBTOR_FISCAL_CODE_1_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(DEBTOR_FISCAL_CODE_1)).thenReturn(searchTokenResponse);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_1, DEBTOR_FISCAL_CODE_1)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @Test
        void getReceiptPdf_Cart_Debtor2_KO_MdAttachNull() throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(CartStatusType.IO_NOTIFIED, null, null, null);
            cart.getPayload().getCart().get(1).setMdAttach(null);
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(DEBTOR_FISCAL_CODE_2_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(DEBTOR_FISCAL_CODE_2)).thenReturn(searchTokenResponse);

            InvalidCartException exception = assertThrows(
                    InvalidCartException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_DEBTOR_2, DEBTOR_FISCAL_CODE_2)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {" "})
        void getReceiptPdf_Cart_KO_AttachmentNameInvalid(String attachmentName) throws ReceiptNotFoundException, FiscalCodeNotAuthorizedException, AttachmentNotFoundException, BlobStorageClientException, CartNotFoundException {
            CartForReceipt cart = getCart(CartStatusType.IO_NOTIFIED, null, null, null);
            cart.getPayload().setMdAttachPayer(ReceiptMetadata.builder().name(attachmentName).build());
            when(cartReceiptCosmosClient.getCartForReceiptDocument(CART_ID)).thenReturn(cart);

            SearchTokenResponse searchTokenResponse = new SearchTokenResponse();
            searchTokenResponse.setToken(PAYER_FISCAL_CODE_TOKENIZED);
            when(tokenizerService.getSearchTokenResponse(PAYER_FISCAL_CODE)).thenReturn(searchTokenResponse);

            AttachmentNotFoundException exception = assertThrows(
                    AttachmentNotFoundException.class,
                    () -> sut.getReceiptPdf(THIRD_PARTY_ID_CART_PAYER, PAYER_FISCAL_CODE)
            );
            assertEquals(PDFS_716, exception.getErrorCode());

            verifyNoInteractions(generatorClient);
            verify(cartReceiptCosmosClient).getCartForReceiptDocument(CART_ID);
            verify(receiptCosmosClient, never()).getReceiptDocument(anyString());
            verify(receiptBlobClient, never()).getAttachmentFromBlobStorage(anyString());
        }

        private CartForReceipt getCart(CartStatusType cartStatusType, Integer errorCodePayer, Integer errorCodeDebtor1, Integer errorCodeDebtor2) {
            return CartForReceipt.builder()
                    .cartId(CART_ID)
                    .status(cartStatusType)
                    .payload(
                            Payload.builder()
                                    .mdAttachPayer(ReceiptMetadata.builder().name(ATTACHMENT_NAME_PAYER).build())
                                    .payerFiscalCode(PAYER_FISCAL_CODE_TOKENIZED)
                                    .reasonErrPayer(errorCodePayer != null ? ReasonError.builder().code(errorCodePayer).build() : null)
                                    .cart(
                                            List.of(
                                                    CartPayment.builder()
                                                            .debtorFiscalCode(DEBTOR_FISCAL_CODE_1_TOKENIZED)
                                                            .mdAttach(ReceiptMetadata.builder().name(ATTACHMENT_NAME_DEBTOR_1).build())
                                                            .reasonErrDebtor(errorCodeDebtor1 != null ? ReasonError.builder().code(errorCodeDebtor1).build() : null)
                                                            .bizEventId(DEBTOR_1_EVENT_ID)
                                                            .build(),
                                                    CartPayment.builder()
                                                            .debtorFiscalCode(DEBTOR_FISCAL_CODE_2_TOKENIZED)
                                                            .mdAttach(ReceiptMetadata.builder().name(ATTACHMENT_NAME_DEBTOR_2).build())
                                                            .reasonErrDebtor(errorCodeDebtor2 != null ? ReasonError.builder().code(errorCodeDebtor2).build() : null)
                                                            .bizEventId(DEBTOR_2_EVENT_ID)
                                                            .build()
                                            )
                                    )
                                    .build())
                    .build();
        }
    }
}
