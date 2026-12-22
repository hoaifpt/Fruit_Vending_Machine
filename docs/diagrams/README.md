# Diagram của 7 report FreshVend (bản cuối 08/12/2026)

Mỗi hình có 1 file .png (ảnh đúng như trong report) và 1 file .drawio. R7 dùng lại các hình của R1–R6, cột "R7" là số hình trong R7. R5 không có hình. Các hình 2–20 của R6 là ảnh chụp màn hình, không phải diagram, nên không đưa vào.

File .drawio của R3 Hình 5 là nguồn vẽ thật, sửa được từng khối. Các file .drawio còn lại chứa ảnh PNG đặt trong draw.io (mở và chú thích được, nhưng không sửa được từng khối), vì repo và thư mục tài liệu không có nguồn vẽ gốc.

| File | Report | Hình | R7 | Tên hình | Nguồn .drawio |
|---|---|---|---|---|---|
| R1-Figure01_FreshVend_exchanges_data_with_three_user_roles | R1 | 1 | 1 | FreshVend exchanges data with three user roles (Customer, Staff, Administrator) and two external systems (payOS and the ESP32 controller of the machine); it uses no e-mail, SMS, map or AI service. Source: docs/diagrams/R1-Figure01_Context.drawio. | embedded image |
| R2-Figure01_The_project_delivered_four_completed_iterations_by | R2 | 1 | 2 | The project delivered four completed iterations by 16/11/2026 and plans the frontend, integration and system-test iteration until 19/12/2026; Defense 1.1 and the demo of the real machine take place on 09/12/2026; the final submission date is still to be added. Source: docs/diagrams/R2-Figure01_Gantt.drawio. | embedded image |
| R3-Figure01_FreshVend_context_diagram_reused_from_Report_1_Fig | R3 | 1 | 3 | FreshVend context diagram, reused from Report 1 Figure 1. Source: R1-Figure01_Context.drawio in the project documents folder (Diagrams/R1). | embedded image |
| R3-Figure02_WF_01_Customer_purchase_and_payment_and_WF_02_Disp | R3 | 2 | 4 | WF-01 Customer purchase and payment and WF-02 Dispense and failure reconciliation (UML activity diagram). Source: R3-Figure02_Activity_Purchase_Dispense.drawio in the project documents folder (Diagrams/R3). | embedded image |
| R3-Figure03_WF_03_Restock_and_expiry_control | R3 | 3 | 5 | WF-03 Restock and expiry control (UML activity diagram). Source: R3-Figure03_Activity_Restock_Expiry.drawio in the project documents folder (Diagrams/R3). | embedded image |
| R3-Figure04_WF_04_Cold_chain_monitoring_and_Maintenance_Mode | R3 | 4 | 6 | WF-04 Cold-chain monitoring and Maintenance Mode (UML activity diagram). Source: R3-Figure04_Activity_Cold_Chain.drawio in the project documents folder (Diagrams/R3). | embedded image |
| R3-Figure05_FreshVend_use_case_diagram | R3 | 5 | 7 | FreshVend use case diagram (UML 2.5); green use cases were added after Review 2 (UC-26 on 08/12/2026). Source: R3-Figure05_UseCase.drawio in the project documents folder (Diagrams/R3). | editable source (redrawn 08/12) |
| R3-Figure06_Order_state_model | R3 | 6 | 8 | Order state model (UML state machine); guards cite business rules. Source: R3-Figure06_Order_StateMachine.drawio in the project documents folder (Diagrams/R3). | embedded image |
| R3-Figure07_Kiosk_screen_navigation_UI_01_to_UI_09 | R3 | 7 | 9 | Kiosk screen navigation, UI-01 to UI-09 (former codes K-01 to K-09) (UML state machine). Source: Figure03_KioskStateMachine.mmd in the project documents folder (Diagrams/Rp3). | embedded image |
| R3-Figure08_Web_portal_screen_navigation_UI_10_to_UI_29 | R3 | 8 | 10 | Web portal screen navigation, UI-10 to UI-29 (UML state machine; UI-30 Audit Log is opened from the menu group of the Administrator and is not drawn); guards name the permissions of Table 22. Source: R3-Figure08_WebPortalNavigation.drawio in the project documents folder (Diagrams/R3). | embedded image |
| R3-Figure09_Deployment_diagram_of_the_FreshVend_system | R3 | 9 | 11 | Deployment diagram of the FreshVend system (UML 2.5). Source: Figure02_Deployment.drawio in the project documents folder (Diagrams/Rp3). | embedded image |
| R3-Figure10_Order_creation_and_VietQR_payment_via_payOS | R3 | 10 | 12 | Order creation and VietQR payment via payOS (UML sequence diagram). Source: Figure07_PaymentSequence.mmd in the project documents folder (Diagrams/Rp3). | embedded image |
| R3-Figure11_Dispense_command_and_result | R3 | 11 | 13 | Dispense command and result (UML sequence diagram). Source: Figure08_DispenseSequence.mmd in the project documents folder (Diagrams/Rp3). | embedded image |
| R3-Figure12_Entity_relationship_diagram | R3 | 12 | 14 | Entity relationship diagram (Crow's Foot notation); entities 21-28 (green) were added after Review 2. Source: R3-Figure12_ERD.mmd in the project documents folder (Diagrams/R3). | embedded image; Mermaid source .mmd |
| R4-Figure01_Component_diagram | R4 | 1 | 15 | Component diagram | embedded image |
| R4-Figure02_Deployment_diagram | R4 | 2 | 16 | Deployment diagram | embedded image |
| R4-Figure03_Backend_packages | R4 | 3 | 17 | Backend packages (number of Java files) | embedded image |
| R4-Figure04_Conceptual_ERD_stock_and_sales | R4 | 4 | 18 | Conceptual ERD - stock and sales | embedded image |
| R4-Figure05_Conceptual_ERD_accounts_monitoring_and_operations | R4 | 5 | 19 | Conceptual ERD - accounts, monitoring and operations | embedded image |
| R4-Figure06_Class_diagram_order_and_payment | R4 | 6 | 20 | Class diagram - order and payment | embedded image |
| R4-Figure07_Class_diagram_dispensing_over_MQTT | R4 | 7 | 21 | Class diagram - dispensing over MQTT | embedded image |
| R4-Figure08_Class_diagram_alerts_work_orders_restock_and_maint | R4 | 8 | 22 | Class diagram - alerts, work orders, restock and maintenance plans | embedded image |
| R4-Figure09_Sequence_diagram_create_order_and_payment_attempt | R4 | 9 | 23 | Sequence diagram - create order and payment attempt | embedded image |
| R4-Figure10_Sequence_diagram_payment_webhook_to_dispense_resul | R4 | 10 | 24 | Sequence diagram - payment webhook to dispense result | embedded image |
| R4-Figure11_Sequence_diagram_dispense_resend_and_timeout_sweep | R4 | 11 | 25 | Sequence diagram - dispense resend and timeout sweep | embedded image |
| R4-Figure12_Sequence_diagram_record_a_refund | R4 | 12 | 26 | Sequence diagram - record a refund | embedded image |
| R4-Figure13_Flowchart_OrderReservationService | R4 | 13 | 27 | Flowchart - OrderReservationService.selectHead | embedded image |
| R6-Figure01_Installation_overview | R6 | 1 | 28 | Installation overview: local and staging. Source: R6-Figure01_Installation_Overview.drawio in the project documents folder (Diagrams/R6). | embedded image |
