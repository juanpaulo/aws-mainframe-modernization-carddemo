       identification division.
       program-id. COBDATFT.
       data division.
       linkage section.
           copy CODATECN.
       procedure division using CODATECN-REC.
           if not YYYY-MM-DD-IN or not YYYYMMDD-OP
               display 'Unsupported COBDATFT conversion' upon syserr
               stop run returning 99
           end-if
           move CODATECN-INP-DATE(1:4) to CODATECN-0UT-DATE(1:4)
           move CODATECN-INP-DATE(6:2) to CODATECN-0UT-DATE(5:2)
           move CODATECN-INP-DATE(9:2) to CODATECN-0UT-DATE(7:2)
      * The assembler's type-2 success path falls through to GOTOERR.
           move 'INVALID INPUT' to CODATECN-ERROR-MSG
           goback.
