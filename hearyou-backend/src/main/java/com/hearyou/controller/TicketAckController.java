package com.hearyou.controller;

import com.hearyou.alert.EscalationStateMachineService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Counselor ACK Callback Endpoint (invoked from Feishu/WeCom interactive crisis card button).
 */
@RestController
@RequestMapping("/api/v1/tickets")
@RequiredArgsConstructor
public class TicketAckController {

    private final EscalationStateMachineService escalationStateMachine;

    @PostMapping("/{ticketNo}/ack")
    public ResponseEntity<Map<String, Object>> acknowledgeTicket(
            @PathVariable String ticketNo,
            @RequestParam(defaultValue = "MOCK_L1_PRIMARY") String counselorCode) {
        boolean acked = escalationStateMachine.acknowledgeTicket(ticketNo, counselorCode);
        return ResponseEntity.ok(Map.of(
                "ticketNo", ticketNo,
                "acked", acked,
                "counselorCode", counselorCode,
                "status", acked ? "ACKED" : "LOCK_BUSY"
        ));
    }
}
