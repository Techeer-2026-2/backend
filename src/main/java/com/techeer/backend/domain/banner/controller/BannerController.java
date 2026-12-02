package com.techeer.backend.domain.banner.controller;

import com.techeer.backend.domain.banner.dto.BannerResponse;
import com.techeer.backend.domain.banner.service.BannerService;
import com.techeer.backend.global.exception.BusinessException;
import com.techeer.backend.global.exception.ErrorCode;
import com.techeer.backend.global.exception.ErrorResponse;
import com.techeer.backend.global.resolver.MemberId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Banner", description = "배너 노출 (연령대 매칭)")
public class BannerController {

    private final BannerService bannerService;

    @Operation(
            summary = "배너 매칭",
            description = "로그인한 회원의 연령대·성별에 맞는 진행 중 캠페인 중 1개를 골라 돌려준다. "
                    + "이 단계에서는 예산을 차감하지 않는다. 응답의 notificationId 는 화면에 실제로 보인 뒤 "
                    + "POST /api/v1/banners/impressions/{notificationId}/confirm 으로 확인해야 과금된다. "
                    + "회원은 Authorization: Bearer 회원 access token(또는 X-Member-Id 헤더)으로 식별한다. "
                    + "연령대를 입력하지 않은 회원(PATCH /api/v1/me 로 입력)은 204 를 받는다.")
    @ApiResponse(responseCode = "200", description = "매칭된 배너")
    @ApiResponse(responseCode = "204", description = "매칭되는 진행 중 캠페인이 없거나 회원 연령대가 비어 있음",
            content = @Content)
    @ApiResponse(responseCode = "400", description = "회원 식별 헤더가 없거나 올바르지 않음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "토큰이 올바르지 않음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "404", description = "없거나 탈퇴한 회원",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @GetMapping("/banners/match")
    public ResponseEntity<BannerResponse> matchBanner(
            @Parameter(hidden = true) @MemberId Long memberId,
            @Parameter(description = "요청 ID (UUID). 재시도는 같은 값을 보낸다. 없으면 400")
            @RequestHeader(value = "X-Request-Id", required = false) String requestId) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) {
            throw new BusinessException(ErrorCode.BANNER_REQUEST_ID_REQUIRED);
        }
        return bannerService.matchBanner(memberId, requestId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @Operation(
            summary = "배너 노출 확인",
            description = "화면에 실제로 보인 배너의 notificationId 를 보낸다. 처음 확인하면 예산을 차감하고 노출을 기록한다. "
                    + "같은 notificationId 를 다시 보내도 한 번만 차감된다. 다른 회원의 notificationId 는 404 다.")
    @ApiResponse(responseCode = "200", description = "확인 완료 (이미 확인된 노출이면 차감 없이 200)", content = @Content)
    @ApiResponse(responseCode = "404", description = "없거나 본인 노출이 아님",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "광고가 중지·종료됐거나 예산이 모자람",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/banners/impressions/{notificationId}/confirm")
    public ResponseEntity<Void> confirmImpression(
            @Parameter(hidden = true) @MemberId Long memberId,
            @Parameter(description = "매칭 응답의 notificationId") @PathVariable String notificationId) {
        bannerService.confirmImpression(memberId, notificationId);
        return ResponseEntity.ok().build();
    }
}
